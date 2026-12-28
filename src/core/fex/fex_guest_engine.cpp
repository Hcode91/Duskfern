// SPDX-License-Identifier: MIT

#include "fex_guest_engine.h"

// Ucontext layout only — do not include pthread.h here. pthread → semaphore →
// assert → log → spdlog, which the FEXCore-only guest harness does not provide.
#include "core/libraries/kernel/threads/exception.h"
#include "Common/Config.h"
#include "Common/HostFeatures.h"
#include <FEXCore/Config/Config.h>
#include <FEXCore/Core/CodeCache.h>
#include <FEXCore/Core/Context.h>
#include <FEXCore/Core/CoreState.h>
#include <FEXCore/Core/SignalDelegator.h>
#include <FEXCore/Core/X86Enums.h>
#include <FEXCore/Debug/InternalThreadState.h>
#include <FEXCore/HLE/SourcecodeResolver.h>
#include <FEXCore/HLE/SyscallHandler.h>
#include <FEXCore/Utils/ArchHelpers/Arm64.h>
#include <FEXCore/Utils/LogManager.h>

#include <dirent.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <unistd.h>
#include <ucontext.h>

#include <array>
#include <algorithm>
#include <atomic>
#include <cerrno>
#include <charconv>
#include <cstdlib>
#include <cstring>
#include <cstdio>
#include <fstream>

// Weak fallback when exception.cpp is not linked (fexcore-guest-harness).
// Full shadPS4 provides the strong definition that reads g_curthread.
namespace Libraries::Kernel {
__attribute__((weak)) u64 FexCurrentGuestStackTop() noexcept {
  return 0;
}
} // namespace Libraries::Kernel
#include <limits>
#include <map>
#include <mutex>
#include <set>
#include <optional>
#include <shared_mutex>
#include <span>
#include <string>
#include <thread>
#include <tuple>
#include <unordered_map>
#include <unordered_set>
#include <utility>
#include <vector>

namespace Core::Fex {
namespace {

constexpr long kRequiredPageSize = 4096;
constexpr uint32_t kFexBlockTraceLimit = 256;
constexpr uint64_t kAddLeft = 0x1122'3344'5566'7788ULL;
constexpr uint64_t kAddRight = 0x0102'0304'0506'0708ULL;
constexpr uint64_t kXorLeft = 0xfedc'ba98'7654'3210ULL;
constexpr uint64_t kXorRight = 0x0f0f'0f0f'0f0f'0f0fULL;
constexpr uint64_t kStackSentinel = 0xaabb'ccdd'eeff'0011ULL;
constexpr uint64_t kUnalignedSentinel = 0x8877'6655'4433'2211ULL;
constexpr uint64_t kThreadSentinelA = 0x1111'2222'3333'4444ULL;
constexpr uint64_t kThreadSentinelB = 0x5555'6666'7777'8888ULL;
constexpr uint64_t kCallbackInput = 0x1020'3040'5060'7080ULL;
constexpr uint64_t kInvalidationInitial = 0x0123'4567'89ab'cdefULL;
constexpr uint64_t kInvalidationUpdated = 0xfedc'ba98'7654'3210ULL;

std::atomic_uint32_t FexBlockTraceCount {};

// Forward-declare so ActiveFexExecution can hold the HLE bridge for deferred flush.
class BridgeSyscallHandler;

struct ActiveFexExecutionState final {
  FEXCore::Context::Context* Context {};
  FEXCore::Core::InternalThreadState* Thread {};
  FEXCore::SignalDelegator* SignalDelegator {};
  BridgeSyscallHandler* Syscalls {};
};

thread_local ActiveFexExecutionState ActiveFexExecution;

// PocketOberon: ahead-of-time translated code.
//
// FEX can save the ARM64 code it generates for a guest binary into a "code cache" file and map it
// back in later, falling back to its just-in-time translator for anything the cache lacks. Its
// own frontends only know Linux ELF and Windows PE files, so this registry tells FEX about the
// PS4 modules the linker loads (eboot.bin, game and system .prx files):
// - LookupExecutableFileSection reports which module an address belongs to.
// - In generate mode every known function of every module is translated and saved, one cache
//   file per 3/4 of a FEX code buffer, so nothing is lost when a buffer fills.
// - In play mode the caches are mapped and their pages are relocated lazily on first execution
//   (HandleCodeCacheFault), and every block FEX still has to translate is appended to a code map,
//   so the next generate run also covers it.
// Everything is written on the device from the player's own game files.
struct AotLoadedCache final {
  void* Mapping {MAP_FAILED};
  size_t MappingSize {};
  fextl::unique_ptr<FEXCore::MappedCodeCacheFile> Cache;

  ~AotLoadedCache() {
    Cache.reset();
    if (Mapping != MAP_FAILED) munmap(Mapping, MappingSize);
  }
};

struct AotModuleState final {
  FEXCore::ExecutableFileInfo Info;
  std::optional<FEXCore::ExecutableFileSectionInfo> Section;
  std::string Name;
  std::uintptr_t Base {};
  std::size_t Size {};
  std::vector<GuestExecutionRange> CodeRanges;
  std::vector<std::uint64_t> FunctionOffsets;
  std::vector<std::unique_ptr<AotLoadedCache>> Caches;
  bool CachesLoaded {};
};

class AotCodeMapOpener final : public FEXCore::CodeMapOpener {
public:
  std::string Path;
  int OpenCodeMapFile() override {
    if (Path.empty()) return -1;
    return open(Path.c_str(), O_CREAT | O_WRONLY | O_APPEND | O_CLOEXEC, 0600);
  }
};

struct AotRegistry final {
  std::shared_mutex Mutex;
  std::map<std::uintptr_t, std::unique_ptr<AotModuleState>> Modules;
  FEXCore::Context::Context* Context {};
  BridgeSyscallHandler* Syscalls {};
  std::string Dir;
  bool Generate {};
  bool CachingEnabled {};
  bool Configured {};
  std::atomic_bool HasCaches {};
  std::mutex FinalizeMutex;
  AotCodeMapOpener CodeMapOpener;
};

AotRegistry& Aot() {
  static AotRegistry registry;
  return registry;
}

std::string AotHex(std::uint64_t value) {
  char text[17];
  std::snprintf(text, sizeof(text), "%016llx", static_cast<unsigned long long>(value));
  return text;
}

std::string AotCachePrefix(const AotModuleState& module) {
  return module.Name + "-" + AotHex(module.Info.FileId) + ".";
}

std::vector<std::string> AotListDir(const std::string& dir) {
  std::vector<std::string> names;
  if (DIR* handle = opendir(dir.c_str())) {
    while (const dirent* entry = readdir(handle)) names.emplace_back(entry->d_name);
    closedir(handle);
  }
  std::sort(names.begin(), names.end());
  return names;
}

// Reads POCKETOBERON_AOT_DIR / POCKETOBERON_AOT_GENERATE once, before FEX's config is applied.
void AotConfigure() {
  auto& aot = Aot();
  if (aot.Configured) return;
  aot.Configured = true;
  const char* dir = std::getenv("POCKETOBERON_AOT_DIR");
  if (dir == nullptr || *dir == '\0') return;
  aot.Dir = dir;
  while (aot.Dir.size() > 1 && aot.Dir.back() == '/') aot.Dir.pop_back();
  mkdir(aot.Dir.c_str(), 0700);
  const char* generate = std::getenv("POCKETOBERON_AOT_GENERATE");
  aot.Generate = generate != nullptr && *generate != '\0' && *generate != '0';
  bool haveCaches = false;
  for (const auto& name : AotListDir(aot.Dir)) {
    if (name.size() > 4 && name.ends_with(".fxc")) haveCaches = true;
  }
  // Cached code is only valid for code generated with the same settings, so FEX must run with
  // code caching on both when generating and when loading (it changes how constants are emitted).
  aot.CachingEnabled = aot.Generate || haveCaches;
  std::fprintf(stderr, "POCKETOBERON_AOT dir=%s generate=%d caching=%d\n", aot.Dir.c_str(),
               aot.Generate ? 1 : 0, aot.CachingEnabled ? 1 : 0);
}

// Caller holds the registry lock exclusively and the context's code invalidation mutex.
void AotLoadModuleCaches(AotModuleState& module, FEXCore::Context::Context& context) {
  auto& aot = Aot();
  if (module.CachesLoaded || !aot.CachingEnabled || aot.Generate || aot.Dir.empty()) return;
  module.CachesLoaded = true;
  const auto prefix = AotCachePrefix(module);
  size_t loaded = 0;
  for (const auto& name : AotListDir(aot.Dir)) {
    if (!name.starts_with(prefix) || !name.ends_with(".fxc")) continue;
    const auto path = aot.Dir + "/" + name;
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) continue;
    struct stat info {};
    if (fstat(fd, &info) != 0 || info.st_size <= 0) {
      close(fd);
      continue;
    }
    auto entry = std::make_unique<AotLoadedCache>();
    entry->MappingSize = static_cast<size_t>(info.st_size);
    entry->Mapping = mmap(nullptr, entry->MappingSize, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (entry->Mapping == MAP_FAILED) continue;
    auto span = std::span {static_cast<std::byte*>(entry->Mapping), entry->MappingSize};
    entry->Cache = context.GetCodeCache().LoadCache(span, module.Info, module.Base);
    if (!entry->Cache) {
      std::fprintf(stderr, "POCKETOBERON_AOT load_failed file=%s\n", name.c_str());
      continue;
    }
    context.GetCodeCache().RegisterMappedCodeBuffer(*entry->Cache);
    context.GetCodeCache().EnableLoadedSection(nullptr, *entry->Cache, *module.Section);
    module.Caches.push_back(std::move(entry));
    ++loaded;
  }
  if (loaded != 0) aot.HasCaches.store(true, std::memory_order_release);
  std::fprintf(stderr, "POCKETOBERON_AOT module=%s base=%#lx id=%s caches=%zu\n", module.Name.c_str(),
               static_cast<unsigned long>(module.Base), AotHex(module.Info.FileId).c_str(), loaded);
}

void AotAttachContext(FEXCore::Context::Context& context, BridgeSyscallHandler& syscalls) {
  auto& aot = Aot();
  std::scoped_lock invalidation {context.GetCodeInvalidationMutex()};
  std::unique_lock lock {aot.Mutex};
  aot.Context = &context;
  aot.Syscalls = &syscalls;
  if (aot.Dir.empty()) return;
  if (!aot.Generate) {
    // Record every block that still has to be translated while playing.
    char name[96];
    std::snprintf(name, sizeof(name), "/codemap-%ld-%d.bin", static_cast<long>(time(nullptr)),
                  static_cast<int>(getpid()));
    aot.CodeMapOpener.Path = aot.Dir + name;
    context.SetCodeMapWriter(fextl::make_unique<FEXCore::CodeMapWriter>(aot.CodeMapOpener, false));
  }
  for (auto& [_, module] : aot.Modules) AotLoadModuleCaches(*module, context);
}

void AotDetachContext(FEXCore::Context::Context& context) {
  auto& aot = Aot();
  std::unique_lock lock {aot.Mutex};
  if (aot.Context != &context) return;
  context.FlushAndCloseCodeMap();
  aot.HasCaches.store(false, std::memory_order_release);
  for (auto& [_, module] : aot.Modules) {
    module->Caches.clear();
    module->CachesLoaded = false;
  }
  aot.Context = nullptr;
  aot.Syscalls = nullptr;
}

std::optional<FEXCore::ExecutableFileSectionInfo> AotLookupSection(std::uint64_t address) {
  auto& aot = Aot();
  std::shared_lock lock {aot.Mutex};
  auto it = aot.Modules.upper_bound(static_cast<std::uintptr_t>(address));
  if (it == aot.Modules.begin()) return std::nullopt;
  --it;
  const auto& module = *it->second;
  if (address >= module.Base + module.Size) return std::nullopt;
  return module.Section;
}

struct PendingOrbisSignalState final {
  std::uintptr_t Handler {};
  int OrbisSig {};
  bool Pending {};
  bool Flushing {};
  // Host aarch64 snapshot at kill time so we can spill SRA → guest GPRs before
  // HandleCallback (mid-JIT live state is NOT in CurrentFrame).
  bool HasHostSnapshot {};
  std::uintptr_t HostPc {};
  std::array<std::uint64_t, 31> HostGprs {};
};
thread_local PendingOrbisSignalState PendingOrbisSignal {};

class FexExecutionSignalScope final {
public:
  FexExecutionSignalScope(FEXCore::Context::Context& context,
                          FEXCore::Core::InternalThreadState* thread,
                          FEXCore::SignalDelegator* signalDelegator,
                          BridgeSyscallHandler* syscalls = nullptr)
    : Previous {ActiveFexExecution} {
    ActiveFexExecution = {&context, thread, signalDelegator, syscalls};
  }

  FexExecutionSignalScope(const FexExecutionSignalScope&) = delete;
  FexExecutionSignalScope& operator=(const FexExecutionSignalScope&) = delete;

  ~FexExecutionSignalScope() {
    ActiveFexExecution = Previous;
  }

private:
  ActiveFexExecutionState Previous;
};

void FexMessageHandler(LogMan::DebugLevels level, const char* message) {
  if (message == nullptr) return;
  if (std::strstr(message, "Guest x86 Begin") != nullptr) {
    const auto index = FexBlockTraceCount.fetch_add(1, std::memory_order_relaxed);
    if (index < kFexBlockTraceLimit) {
      std::fprintf(stderr, "BACHATA_FEX_BLOCK index=%u %s\n", index, message);
    }
  } else if (level <= LogMan::ERROR) {
    std::fprintf(stderr, "BACHATA_FEX_ERROR level=%u %s\n", static_cast<unsigned>(level),
                 message);
  }
}

EngineFailure Failure(EngineStage stage, int error) {
  return {stage, error == 0 ? EIO : error};
}

bool Contains(const GuestExecutionRange& range, std::uintptr_t address, std::size_t size) {
  if (range.Begin == 0 || range.Size == 0 || size == 0 || address < range.Begin) {
    return false;
  }
  const auto rangeEnd = range.Begin + range.Size;
  const auto addressEnd = address + size;
  return rangeEnd >= range.Begin && addressEnd >= address && addressEnd <= rangeEnd;
}

bool RangesOverlap(const GuestExecutionRange& lhs, const GuestExecutionRange& rhs) {
  const auto lhsEnd = lhs.Begin + lhs.Size;
  const auto rhsEnd = rhs.Begin + rhs.Size;
  return lhsEnd >= lhs.Begin && rhsEnd >= rhs.Begin && lhs.Begin < rhsEnd && rhs.Begin < lhsEnd;
}

// Guest code ranges already found mapped, readable and sealed. Almost all of them are the pages
// that calls out of guest code go through. There is one per HLE function, well over a thousand,
// and they stay as they are until the process ends, so checking them once is enough.
class CheckedCodeRanges final {
public:
  bool Contains(const GuestExecutionRange& range) {
    std::shared_lock lock {Mutex};
    const auto found = Ranges.find(range.Begin);
    return found != Ranges.end() && found->second == range.Size;
  }

  void Add(std::span<const GuestExecutionRange> ranges) {
    std::unique_lock lock {Mutex};
    for (const auto& range : ranges) {
      if (range.Executable && !range.Writable) Ranges[range.Begin] = range.Size;
    }
  }

private:
  std::shared_mutex Mutex;
  std::unordered_map<std::uintptr_t, std::size_t> Ranges;
};

CheckedCodeRanges& CheckedCode() {
  static CheckedCodeRanges checked;
  return checked;
}

// Checks all ranges in one pass over the process's mappings. The ranges must be sorted by address
// and must not overlap. This runs for every guest thread and for every call from a host thread into
// guest code, and the list of mappings is thousands of lines long, so it must not be read once per
// range: that took one to two seconds per thread.
EngineResult<bool> ValidateHostMappings(std::span<const GuestExecutionRange> ranges) {
  if (ranges.empty()) return true;
  std::ifstream maps {"/proc/self/maps"};
  if (!maps.is_open()) {
    const auto error = errno == 0 ? EACCES : errno;
    std::fprintf(stderr, "BACHATA_FEX_MAPPING_FAIL reason=proc_maps_open error=%d ranges=%zu\n", error,
                 ranges.size());
    return Failure(EngineStage::Mapping, error);
  }

  size_t index = 0;
  std::uintptr_t covered = ranges[0].Begin;
  std::string line;
  while (index < ranges.size() && std::getline(maps, line)) {
    std::uintptr_t begin {};
    std::uintptr_t end {};
    const char* const text = line.data();
    const char* const textEnd = text + line.size();
    const auto first = std::from_chars(text, textEnd, begin, 16);
    if (first.ec != std::errc {} || first.ptr == textEnd || *first.ptr != '-') continue;
    const auto second = std::from_chars(first.ptr + 1, textEnd, end, 16);
    if (second.ec != std::errc {} || textEnd - second.ptr < 5) continue;
    const char* const permissions = second.ptr + 1;

    // One mapping can hold several ranges, and one range can span several mappings.
    while (index < ranges.size() && end > covered && begin <= covered) {
      const auto& range = ranges[index];
      // FEX translates guest instructions into its own executable code cache. Guest code only
      // needs to be readable on the host, and must be sealed against writes before translation.
      const bool badCode = range.Executable && (permissions[0] != 'r' || permissions[1] == 'w');
      const bool badData = range.Writable && (permissions[1] != 'w' || permissions[2] == 'x');
      if (badCode || badData) {
        std::fprintf(stderr,
                     "BACHATA_FEX_MAPPING_FAIL reason=%s error=%d begin=%#lx size=%#lx executable=%d "
                     "writable=%d host_begin=%#lx host_end=%#lx host_permissions=%.4s\n",
                     badCode ? "host_guest_code_permission" : "host_write_permission", EACCES,
                     static_cast<unsigned long>(range.Begin), static_cast<unsigned long>(range.Size),
                     range.Executable, range.Writable, static_cast<unsigned long>(begin),
                     static_cast<unsigned long>(end), permissions);
        return Failure(EngineStage::Mapping, EACCES);
      }
      const auto rangeEnd = range.Begin + range.Size;
      covered = std::min(end, rangeEnd);
      if (covered != rangeEnd) break;
      if (++index < ranges.size()) covered = ranges[index].Begin;
    }
    if (index < ranges.size() && begin > covered) break;
  }
  if (index == ranges.size()) return true;

  const auto& range = ranges[index];
  std::fprintf(stderr,
               "BACHATA_FEX_MAPPING_FAIL reason=host_mapping_gap error=%d begin=%#lx size=%#lx "
               "executable=%d writable=%d covered=%#lx\n",
               EFAULT, static_cast<unsigned long>(range.Begin),
               static_cast<unsigned long>(range.Size), range.Executable, range.Writable,
               static_cast<unsigned long>(covered));
  return Failure(EngineStage::Mapping, EFAULT);
}

EngineResult<bool> ValidateRequest(const GuestExecutionRequest& request) {
  if (request.Rip == 0 || request.Rsp == 0 || request.MappedRanges.empty()) {
    return Failure(EngineStage::Request, EINVAL);
  }

  bool executableRip = false;
  bool writableStack = false;
  for (size_t index = 0; index < request.MappedRanges.size(); ++index) {
    const auto& range = request.MappedRanges[index];
    if (range.Begin == 0 || range.Size == 0 || range.Begin % kRequiredPageSize != 0 ||
        range.Size % kRequiredPageSize != 0 || range.Begin + range.Size < range.Begin) {
      return Failure(EngineStage::Request, EINVAL);
    }
    if (range.Executable && range.Writable) {
      std::fprintf(stderr,
                   "BACHATA_FEX_MAPPING_FAIL reason=guest_wx error=%d index=%zu begin=%#lx "
                   "size=%#lx\n",
                   EACCES, index, static_cast<unsigned long>(range.Begin),
                   static_cast<unsigned long>(range.Size));
      return Failure(EngineStage::Mapping, EACCES);
    }
    executableRip |= range.Executable && Contains(range, request.Rip, 1);
    writableStack |= range.Writable && Contains(range, request.Rsp, 1);
  }

  auto sorted = request.MappedRanges;
  std::ranges::sort(sorted, {}, &GuestExecutionRange::Begin);
  for (size_t index = 1; index < sorted.size(); ++index) {
    const auto& prior = sorted[index - 1];
    const auto& range = sorted[index];
    if (RangesOverlap(range, prior)) {
      std::fprintf(stderr,
                   "BACHATA_FEX_MAPPING_FAIL reason=guest_overlap error=%d previous_begin=%#lx "
                   "previous_size=%#lx begin=%#lx size=%#lx\n",
                   EACCES, static_cast<unsigned long>(prior.Begin),
                   static_cast<unsigned long>(prior.Size), static_cast<unsigned long>(range.Begin),
                   static_cast<unsigned long>(range.Size));
      return Failure(EngineStage::Mapping, EACCES);
    }
  }

  std::erase_if(sorted, [](const GuestExecutionRange& range) {
    return range.Executable && !range.Writable && CheckedCode().Contains(range);
  });
  const auto hostMappings = ValidateHostMappings(sorted);
  if (const auto* failure = std::get_if<EngineFailure>(&hostMappings)) return *failure;
  CheckedCode().Add(sorted);

  if (!executableRip || !writableStack) {
    return Failure(EngineStage::Request, EFAULT);
  }
  return true;
}

class FexConfigLease final {
public:
  static EngineResult<bool> Acquire() {
    std::scoped_lock lock {Mutex};
    if (Users == 0) {
      FEX::Config::InitializeConfigs(FEX::Config::PortableInformation {});
      FEXCore::Config::Initialize();
      FEXCore::Config::Load();
      FEXCore::Config::Set(FEXCore::Config::CONFIG_IS64BIT_MODE, "1");
      FEXCore::Config::Set(FEXCore::Config::CONFIG_DISABLETELEMETRY, "1");
      AotConfigure();
      if (Aot().CachingEnabled) {
        FEXCore::Config::Set(FEXCore::Config::CONFIG_ENABLECODECACHINGWIP, "1");
        FEXCore::Config::Set(FEXCore::Config::CONFIG_ENABLELAZYCODECACHINGWIP, "1");
      }
      // x86 keeps stores in program order for every kind of store, but FEX by default only
      // orders plain integer loads/stores. Vector moves (MOVUPS/MOVDQU struct copies) and
      // REP MOVS/STOS can then become visible to other threads before earlier stores. Unity's
      // incremental GC marks while the game keeps running and relies on x86 ordering: it read
      // an object whose header was not yet visible and crashed in GC_mark_from (Have a Nice
      // Death, CUSA43438). Order those stores too. POCKETOBERON_FEX_FAST_TSO=1 turns it off.
      if (std::getenv("POCKETOBERON_FEX_FAST_TSO") == nullptr) {
        FEXCore::Config::Set(FEXCore::Config::CONFIG_VECTORTSOENABLED, "1");
        FEXCore::Config::Set(FEXCore::Config::CONFIG_MEMCPYSETTSOENABLED, "1");
      }
      const bool traceEnabled = std::getenv("BACHATA_FEX_TRACE") != nullptr;
      FEXCore::Config::Set(FEXCore::Config::CONFIG_X86DISASSEMBLE,
                           traceEnabled ? "1" : "0");
      FexBlockTraceCount.store(0, std::memory_order_relaxed);
      LogMan::Msg::InstallHandler(FexMessageHandler);
    }
    ++Users;
    return true;
  }

  static EngineResult<bool> Release() {
    std::scoped_lock lock {Mutex};
    if (Users == 0) return Failure(EngineStage::Teardown, EINVAL);
    if (--Users == 0) {
      FEXCore::Config::Shutdown();
      LogMan::Msg::UnInstallHandler();
    }
    return true;
  }

private:
  static inline std::mutex Mutex;
  static inline size_t Users {};
};

class Mapping final {
public:
  Mapping(size_t size, int protection)
    : Size {size}
    , Address {mmap(nullptr, size, protection, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0)}
    , LastError {Address == MAP_FAILED ? errno : 0} {}

  Mapping(const Mapping&) = delete;
  Mapping& operator=(const Mapping&) = delete;

  ~Mapping() {
    if (Address != MAP_FAILED && munmap(Address, Size) != 0) {
      std::abort();
    }
  }

  [[nodiscard]] bool IsValid() const {
    return Address != MAP_FAILED;
  }

  [[nodiscard]] int Error() const {
    return LastError;
  }

  [[nodiscard]] void* Get() const {
    return Address;
  }

  [[nodiscard]] EngineResult<bool> Protect(int protection) {
    if (mprotect(Address, Size, protection) != 0) {
      return Failure(EngineStage::Mapping, errno);
    }
    return true;
  }

  [[nodiscard]] EngineResult<bool> Release() {
    if (Address == MAP_FAILED) {
      return true;
    }
    if (munmap(Address, Size) != 0) {
      return Failure(EngineStage::Teardown, errno);
    }
    Address = MAP_FAILED;
    return true;
  }

private:
  size_t Size;
  void* Address;
  int LastError;
};

class CallRetStack final {
public:
  CallRetStack()
    : Address {mmap(nullptr, kAllocationSize, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0)}
    , LastError {Address == MAP_FAILED ? errno : 0} {}

  CallRetStack(const CallRetStack&) = delete;
  CallRetStack& operator=(const CallRetStack&) = delete;

  ~CallRetStack() {
    if (Address != MAP_FAILED && munmap(Address, kAllocationSize) != 0) {
      std::abort();
    }
  }

  [[nodiscard]] bool IsReserved() const {
    return Address != MAP_FAILED;
  }

  [[nodiscard]] int Error() const {
    return LastError;
  }

  [[nodiscard]] EngineResult<bool> MakeWritable() const {
    if (mprotect(StackBase(), FEXCore::Core::InternalThreadState::CALLRET_STACK_SIZE, PROT_READ | PROT_WRITE) != 0) {
      return Failure(EngineStage::Mapping, errno);
    }
    return true;
  }

  void Initialize(FEXCore::Core::InternalThreadState* thread) const {
    thread->CallRetStackBase = StackBase();
    thread->CurrentFrame->State.callret_sp =
      reinterpret_cast<uint64_t>(StackBase()) + FEXCore::Core::InternalThreadState::CALLRET_STACK_SIZE / 4;
  }

private:
  static constexpr size_t kAllocationSize = FEXCore::Core::InternalThreadState::CALLRET_STACK_SIZE + 2 * kRequiredPageSize;

  [[nodiscard]] void* StackBase() const {
    return static_cast<uint8_t*>(Address) + kRequiredPageSize;
  }

  void* Address;
  int LastError;
};

class GuestSegmentState final {
public:
  void Initialize(FEXCore::Core::CPUState& state) {
    state.segment_arrays[FEXCore::Core::CPUState::SEGMENT_ARRAY_INDEX_GDT] = GDT.data();
    state.segment_arrays[FEXCore::Core::CPUState::SEGMENT_ARRAY_INDEX_LDT] = GDT.data();
    state.cs_idx = FEXCore::Core::CPUState::DEFAULT_USER_CS << 3;
    auto* codeSegment = FEXCore::Core::CPUState::GetSegmentFromIndex(state, state.cs_idx);
    FEXCore::Core::CPUState::SetGDTBase(codeSegment, 0);
    FEXCore::Core::CPUState::SetGDTLimit(codeSegment, 0xF'FFFFU);
    state.cs_cached = FEXCore::Core::CPUState::CalculateGDTBase(*codeSegment);
    codeSegment->L = 1;
    codeSegment->D = 0;
  }

private:
  std::array<FEXCore::Core::CPUState::gdt_segment, 32> GDT {};
};

class ThreadScope final {
public:
  ThreadScope(FEXCore::Context::Context& context, FEXCore::Core::InternalThreadState* thread)
    : Context {context}
    , Thread {thread} {}

  ThreadScope(const ThreadScope&) = delete;
  ThreadScope& operator=(const ThreadScope&) = delete;

  ~ThreadScope() {
    if (Thread != nullptr) {
      Context.DestroyThread(Thread);
    }
  }

private:
  FEXCore::Context::Context& Context;
  FEXCore::Core::InternalThreadState* Thread;
};

class BridgeSignalDelegator final : public FEXCore::SignalDelegator {
public:
  explicit BridgeSignalDelegator(uintptr_t callbackReturn)
    : CallbackReturn {callbackReturn} {}

  uintptr_t GetThunkCallbackRET() const override {
    return CallbackReturn;
  }

  void SetThunkCallbackRET(uintptr_t callbackReturn) {
    CallbackReturn = callbackReturn;
  }

private:
  uintptr_t CallbackReturn;
};

class CallbackReturnScope final {
public:
  CallbackReturnScope(BridgeSignalDelegator& delegator, uintptr_t callbackReturn)
    : Delegator {delegator}
    , Previous {delegator.GetThunkCallbackRET()} {
    Delegator.SetThunkCallbackRET(callbackReturn);
  }

  CallbackReturnScope(const CallbackReturnScope&) = delete;
  CallbackReturnScope& operator=(const CallbackReturnScope&) = delete;

  ~CallbackReturnScope() {
    Delegator.SetThunkCallbackRET(Previous);
  }

private:
  BridgeSignalDelegator& Delegator;
  uintptr_t Previous;
};

class BridgeSyscallHandler final : public FEXCore::HLE::SyscallHandler {
public:
  struct InvocationState final {
    std::optional<EngineFailure> Failure;
    uint64_t Result {};
    bool WasInvoked {};
    BridgeSyscallHandler* Owner {};
    FEXCore::Core::InternalThreadState* Thread {};

    void Reset() {
      Failure.reset();
      Result = 0;
      WasInvoked = false;
      Owner = nullptr;
      Thread = nullptr;
    }
  };

// Diagnostics: every 10 s, a thread that made many HLE calls logs its busiest ones, so a guest
// thread spinning on one call (a retry loop, a busy wait) shows up in the log with the
// operation numbers of its calls (BACHATA_FEX_VENEER lines map them to names). Off unless
// POCKETOBERON_HLE_RATE is set: games make several hundred thousand of these calls a second.
static void CountHleCall(uint64_t operation, uint64_t guest_rsp) {
  thread_local std::unordered_map<uint64_t, uint64_t> counts;
  thread_local uint64_t total = 0;
  thread_local auto window_start = std::chrono::steady_clock::now();
  ++counts[operation];
  ++total;
  if ((total & 0x3ff) != 0) return;
  const auto now = std::chrono::steady_clock::now();
  if (now - window_start < std::chrono::seconds{10}) return;
  if (total >= 20000) {
    std::vector<std::pair<uint64_t, uint64_t>> top(counts.begin(), counts.end());
    std::sort(top.begin(), top.end(), [](auto& a, auto& b) { return a.second > b.second; });
    char name[32] = "?";
    pthread_getname_np(pthread_self(), name, sizeof(name));
    std::fprintf(stderr, "BACHATA_HLE_RATE thread=%s calls=%llu in %llds top:", name,
                 static_cast<unsigned long long>(total),
                 static_cast<long long>(std::chrono::duration_cast<std::chrono::seconds>(now - window_start).count()));
    for (size_t i = 0; i < top.size() && i < 6; ++i) {
      std::fprintf(stderr, " op%llu=%llu", static_cast<unsigned long long>(top[i].first),
                   static_cast<unsigned long long>(top[i].second));
    }
    std::fprintf(stderr, "\n");
    // Code addresses on the guest stack of this (hot) call: a rough guest backtrace of the loop.
    std::fprintf(stderr, "BACHATA_HLE_RATE stack op%llu:", static_cast<unsigned long long>(operation));
    if (guest_rsp >= 0x100000000ULL && guest_rsp < 0x900000000ULL) {
      // Read through process_vm_readv: the scan may run past the top of the stack.
      uint64_t words[160] = {};
      const iovec local{words, sizeof(words)};
      const iovec remote{reinterpret_cast<void*>(static_cast<uintptr_t>(guest_rsp)), sizeof(words)};
      const ssize_t got = process_vm_readv(getpid(), &local, 1, &remote, 1, 0);
      const int count = got > 0 ? static_cast<int>(got / 8) : 0;
      int shown = 0;
      for (int i = 0; i < count && shown < 16; ++i) {
        const uint64_t w = words[i];
        if (w >= 0x800000000ULL && w < 0x810000000ULL) {
          std::fprintf(stderr, " +%#x=%#llx", i * 8, static_cast<unsigned long long>(w));
          ++shown;
        }
      }
    }
    std::fprintf(stderr, "\n");
  }
  counts.clear();
  total = 0;
  window_start = now;
}

  class InvocationScope final {
  public:
    InvocationScope(BridgeSyscallHandler& owner, InvocationState& state,
                    FEXCore::Core::InternalThreadState* thread)
      : Previous {ActiveInvocation} {
      state.Reset();
      state.Owner = &owner;
      state.Thread = thread;
      ActiveInvocation = &state;
    }

    InvocationScope(const InvocationScope&) = delete;
    InvocationScope& operator=(const InvocationScope&) = delete;

    ~InvocationScope() {
      ActiveInvocation = Previous;
    }

  private:
    InvocationState* Previous;
  };

  explicit BridgeSyscallHandler(GuestBridge& bridge)
    : Bridge {bridge} {
    OSABI = FEXCore::HLE::SyscallOSABI::OS_GENERIC;
  }

  // Run deferred Orbis exception handler (Unity SIGUSR1 / signal 30) via nested
  // HandleCallback. Mirrors desktop Windows APC ExceptionHandler: guest handler
  // must actually run so GC STW can complete. Never rewrite host RIP/RSP.
  void FlushPendingOrbisSignal() {
    if (!PendingOrbisSignal.Pending || PendingOrbisSignal.Flushing ||
        ActiveFexExecution.Context == nullptr || ActiveFexExecution.Thread == nullptr ||
        PendingOrbisSignal.Handler == 0) {
      return;
    }
    const auto handler = PendingOrbisSignal.Handler;
    const auto sig = PendingOrbisSignal.OrbisSig;
    PendingOrbisSignal.Pending = false;
    PendingOrbisSignal.Handler = 0;
    PendingOrbisSignal.Flushing = true;

    auto* thread = ActiveFexExecution.Thread;
    auto* ctx = ActiveFexExecution.Context;
    auto& state = thread->CurrentFrame->State;
    using namespace FEXCore::X86State;

    // Nested invocation so handler HLE does not clobber the outer syscall frame.
    InvocationState nested_invocation;
    InvocationScope nested_scope {*this, nested_invocation, thread};

    // Guest stack: prefer CurrentFrame RSP when it looks like PS4 VA; otherwise
    // fall back to this pthread's guest stack (first GC kill often arrives before
    // FEX has spilled guest RSP into CurrentFrame — frame holds host values).
    const auto looks_guest = [](uint64_t a) {
      // Tight PS4 user window. Host Android stacks sit at ~0x7e.. / 0x7c.. and
      // must not be used as guest RSP (HandleCallback + x86 stack ops crash).
      return a >= 0x100000000ULL && a < 0x900000000ULL;
    };
    uint64_t work_rsp = state.gregs[REG_RSP];
    if (!looks_guest(work_rsp)) {
      // Prefer Orbis pthread guest stack (strong FexCurrentGuestStackTop in
      // exception.cpp). Harness keeps the weak stub → 0.
      const auto top = Libraries::Kernel::FexCurrentGuestStackTop();
      if (top != 0 && looks_guest(top - 0x100)) {
        work_rsp = top - 0x100;
        std::fprintf(stderr,
                     "BACHATA_FEX_SIGNAL use pthread stack top=%#lx "
                     "(frame_rsp was %#lx)\n",
                     static_cast<unsigned long>(work_rsp),
                     static_cast<unsigned long>(state.gregs[REG_RSP]));
      }
    }

    // Save interrupted frame (may hold host values mid-HLE).
    std::array<uint64_t, 16> saved_gprs {};
    std::copy(std::begin(state.gregs), std::begin(state.gregs) + 16, saved_gprs.begin());
    const uint64_t saved_rip = state.rip;
    const uint64_t saved_rsp = state.gregs[REG_RSP];
    // The handler clobbers vector registers too. At an HLE boundary xmm0 can hold the HLE's
    // floating-point result (or arguments, at entry), so they have to survive the handler.
    decltype(state.xmm) saved_xmm;
    std::memcpy(&saved_xmm, &state.xmm, sizeof(saved_xmm));
    if (!looks_guest(work_rsp)) {
      std::fprintf(stderr,
                   "BACHATA_FEX_SIGNAL flush abort: no guest stack frame_rsp=%#lx\n",
                   static_cast<unsigned long>(saved_rsp));
      PendingOrbisSignal.Pending = true;
      PendingOrbisSignal.Handler = handler;
      PendingOrbisSignal.OrbisSig = sig;
      PendingOrbisSignal.Flushing = false;
      return;
    }

    // Zero guest GPRs for soft handler: frame may contain host SRA garbage that
    // looks like pointers (null+0xf8 SEGV). Keep FS/GS as-is for TLS.
    // Flushes only happen at HLE boundaries, where CurrentFrame holds the real guest registers.
    // Keep the callee-saved ones: a real signal handler starts with the interrupted thread's
    // values in them, and Unity's (Boehm) GC suspend handler relies on that to scan pointers the
    // thread holds only in registers. Zeroing them let the GC free objects still in use.
    constexpr std::array kCalleeSaved {REG_RBX, REG_RBP, REG_R12, REG_R13, REG_R14, REG_R15};
    for (size_t i = 0; i < 16; ++i) {
      state.gregs[i] = 0;
    }
    for (const auto reg : kCalleeSaved) {
      state.gregs[reg] = saved_gprs[reg];
    }
    state.gregs[REG_RSP] = work_rsp;

    // PS4Util soft-handler pattern (Galak-Z):
    //   lea rax, [counter]; inc [rax]
    //   cmp edi, 30; jne fallback
    //   mov rdx, [rsi+0xf8]   // uctx->uc_mcontext.mc_rsp  (offset 0xf8)
    //   mov rdi, rsi          // uctx
    //   mov rcx, [handler_slot]; mov rsi, rdx; jmp rcx
    // So second arg to real Unity handler is mc_rsp — MUST be valid guest SP.
    uint64_t ctx_addr = 0;
    constexpr uint64_t kUcontextBytes =
        (sizeof(Libraries::Kernel::Ucontext) + 0x3full) & ~uint64_t{0x3f};
    if (work_rsp > kUcontextBytes + 0x100) {
      ctx_addr = (work_rsp - kUcontextBytes) & ~uint64_t{0xf};
      auto* uctx = reinterpret_cast<Libraries::Kernel::Ucontext*>(
          static_cast<uintptr_t>(ctx_addr));
      std::memset(uctx, 0, sizeof(*uctx));
      auto& mc = uctx->uc_mcontext;
      // Stack for the real handler (read at uctx+0xf8).
      mc.mc_rsp = work_rsp;
      // The interrupted registers, as the kernel would record them.
      mc.mc_rax = saved_gprs[REG_RAX];
      mc.mc_rbx = saved_gprs[REG_RBX];
      mc.mc_rcx = saved_gprs[REG_RCX];
      mc.mc_rdx = saved_gprs[REG_RDX];
      mc.mc_rsi = saved_gprs[REG_RSI];
      mc.mc_rdi = saved_gprs[REG_RDI];
      mc.mc_rbp = saved_gprs[REG_RBP];
      mc.mc_r8 = saved_gprs[REG_R8];
      mc.mc_r9 = saved_gprs[REG_R9];
      mc.mc_r10 = saved_gprs[REG_R10];
      mc.mc_r11 = saved_gprs[REG_R11];
      mc.mc_r12 = saved_gprs[REG_R12];
      mc.mc_r13 = saved_gprs[REG_R13];
      mc.mc_r14 = saved_gprs[REG_R14];
      mc.mc_r15 = saved_gprs[REG_R15];
      if (looks_guest(saved_rip)) {
        mc.mc_rip = saved_rip;
      } else {
        // Dummy guest RIP in eboot range so stack-walkers see a code address.
        mc.mc_rip = 0x8000000a0ULL;
      }
      mc.mc_fsbase = state.fs_cached;
      mc.mc_gsbase = state.gs_cached;
      mc.mc_fs = static_cast<u16>(state.fs_cached & 0xffff);
      mc.mc_gs = static_cast<u16>(state.gs_cached & 0xffff);
      // Handler stack below the uctx blob.
      state.gregs[REG_RSP] = ctx_addr;
    }
    state.gregs[REG_RDI] = static_cast<uint64_t>(static_cast<uint32_t>(sig));
    state.gregs[REG_RSI] = ctx_addr;

    std::fprintf(stderr,
                 "BACHATA_FEX_SIGNAL flush orbis_sig=%d handler=%#lx ctx=%#lx "
                 "work_rsp=%#lx fs=%#lx\n",
                 sig, static_cast<unsigned long>(handler),
                 static_cast<unsigned long>(ctx_addr),
                 static_cast<unsigned long>(work_rsp),
                 static_cast<unsigned long>(state.fs_cached));
    // Dump first 16 bytes of guest handler + probe QueryExecutableRange.
    {
      const auto range = QueryGuestExecutableRange(thread, handler);
      std::fprintf(stderr,
                   "BACHATA_FEX_SIGNAL handler_range begin=%#lx size=%#lx writable=%d\n",
                   static_cast<unsigned long>(range.Base),
                   static_cast<unsigned long>(range.Size),
                   range.Writable ? 1 : 0);
      const auto* bytes = reinterpret_cast<const unsigned char*>(
          static_cast<uintptr_t>(handler));
      std::fprintf(stderr, "BACHATA_FEX_SIGNAL handler_bytes");
      for (int i = 0; i < 64; ++i) {
        std::fprintf(stderr, " %02x", bytes[i]);
      }
      std::fprintf(stderr, "\n");
      // Global the first LEA likely targets (rip+7+disp32 at +3).
      if (bytes[0] == 0x48 && bytes[1] == 0x8d && bytes[2] == 0x05) {
        const auto disp = static_cast<int32_t>(bytes[3] | (bytes[4] << 8) |
                                               (bytes[5] << 16) | (bytes[6] << 24));
        const auto target = handler + 7 + static_cast<std::uintptr_t>(disp);
        const auto* g = reinterpret_cast<const unsigned char*>(
            static_cast<uintptr_t>(target));
        std::fprintf(stderr,
                     "BACHATA_FEX_SIGNAL lea_target=%#lx qwords=%#lx %#lx %#lx %#lx\n",
                     static_cast<unsigned long>(target),
                     static_cast<unsigned long>(
                         *reinterpret_cast<const uint64_t*>(g)),
                     static_cast<unsigned long>(
                         *reinterpret_cast<const uint64_t*>(g + 8)),
                     static_cast<unsigned long>(
                         *reinterpret_cast<const uint64_t*>(g + 16)),
                     static_cast<unsigned long>(
                         *reinterpret_cast<const uint64_t*>(g + 24)));
        // Real Unity handler slot is typically at lea_target+0x10 (third qword).
        const auto real_fn = *reinterpret_cast<const uint64_t*>(g + 16);
        if (real_fn != 0) {
          const auto* rb = reinterpret_cast<const unsigned char*>(
              static_cast<uintptr_t>(real_fn));
          std::fprintf(stderr, "BACHATA_FEX_SIGNAL real_fn=%#lx bytes",
                       static_cast<unsigned long>(real_fn));
          for (int i = 0; i < 32; ++i) {
            std::fprintf(stderr, " %02x", rb[i]);
          }
          std::fprintf(stderr, "\n");
          // Verify uctx+0xf8 == mc_rsp we wrote.
          if (ctx_addr != 0) {
            const auto at_f8 = *reinterpret_cast<const uint64_t*>(
                static_cast<uintptr_t>(ctx_addr + 0xf8));
            std::fprintf(stderr,
                         "BACHATA_FEX_SIGNAL uctx+0xf8(mc_rsp)=%#lx work_rsp=%#lx\n",
                         static_cast<unsigned long>(at_f8),
                         static_cast<unsigned long>(work_rsp));
          }
        }
      }
    }
    std::fprintf(stderr,
                 "BACHATA_FEX_SIGNAL Exception raised successfully orbis_sig=%d handler=%#lx\n",
                 sig, static_cast<unsigned long>(handler));
    std::fprintf(stderr, "BACHATA_FEX_SIGNAL callback_ret=%#lx\n",
                 static_cast<unsigned long>(thread->CurrentFrame->Pointers.ThunkCallbackRet));

    ctx->HandleCallback(thread, handler);

    std::fprintf(stderr, "BACHATA_FEX_SIGNAL handler returned rip=%#lx rsp=%#lx\n",
                 static_cast<unsigned long>(state.rip),
                 static_cast<unsigned long>(state.gregs[REG_RSP]));

    // Restore interrupted frame for resume (HLE or JIT trampoline).
    std::copy(saved_gprs.begin(), saved_gprs.end(), std::begin(state.gregs));
    std::memcpy(&state.xmm, &saved_xmm, sizeof(saved_xmm));
    state.rip = saved_rip;
    state.gregs[REG_RSP] = saved_rsp;
    PendingOrbisSignal.Flushing = false;
  }

  uint64_t HandleSyscall(FEXCore::Core::CpuStateFrame* frame, FEXCore::HLE::SyscallArguments*) override {
    // Desktop APC ExceptionHandler runs guest handler on the target thread around
    // normal execution. On FEX, host pthread_kill only wakes + queues Pending;
    // deliver here at HLE boundary (entry) so GC STW sees the handler.
    FlushPendingOrbisSignal();
    auto* invocation = ActiveInvocation;
    if (invocation == nullptr) return static_cast<uint64_t>(-EPERM);
    if (frame == nullptr) {
      invocation->Failure = Failure(EngineStage::Bridge, EFAULT);
      return static_cast<uint64_t>(-EFAULT);
    }

    GuestCpu::HleCallFrame hleFrame{};
    hleFrame.operation = frame->State.gregs[FEXCore::X86State::REG_RAX];
    static const bool count_calls = std::getenv("POCKETOBERON_HLE_RATE") != nullptr;
    if (count_calls) [[unlikely]] {
      CountHleCall(hleFrame.operation, frame->State.gregs[FEXCore::X86State::REG_RSP]);
    }
    std::copy(std::begin(frame->State.gregs), std::end(frame->State.gregs), hleFrame.gpr.begin());
    hleFrame.gpr[FEXCore::X86State::REG_RCX] = frame->State.gregs[FEXCore::X86State::REG_R10];
    hleFrame.rsp = frame->State.gregs[FEXCore::X86State::REG_RSP];
    for (size_t index = 0; index < hleFrame.xmm.size(); ++index) {
      hleFrame.xmm[index] = {frame->State.xmm.sse.data[index][0], frame->State.xmm.sse.data[index][1]};
    }
    auto result = Bridge.Invoke(hleFrame);
    if (const auto* error = std::get_if<EngineFailure>(&result)) {
      invocation->Failure = *error;
      frame->State.gregs[FEXCore::X86State::REG_RAX] = static_cast<uint64_t>(-error->Error);
      // Still try to deliver if kill arrived while blocked in host HLE.
      FlushPendingOrbisSignal();
      return frame->State.gregs[FEXCore::X86State::REG_RAX];
    }

    std::copy(hleFrame.gpr.begin(), hleFrame.gpr.end(), std::begin(frame->State.gregs));
    for (size_t index = 0; index < hleFrame.xmm.size(); ++index) {
      frame->State.xmm.sse.data[index][0] = hleFrame.xmm[index][0];
      frame->State.xmm.sse.data[index][1] = hleFrame.xmm[index][1];
    }
    invocation->Result = frame->State.gregs[FEXCore::X86State::REG_RAX];
    invocation->WasInvoked = true;
    // Kill often lands while target is blocked inside host futex/HLE. Flush after
    // Invoke so handler runs before returning to pure guest JIT.
    FlushPendingOrbisSignal();
    return invocation->Result;
  }

  EngineResult<bool> RegisterThread(FEXCore::Core::InternalThreadState* thread,
                                    const std::vector<GuestExecutionRange>& ranges) {
    if (thread == nullptr) return Failure(EngineStage::Thread, EINVAL);
    std::scoped_lock lock {RangesMutex};
    const auto [_, inserted] = ExecutableRanges.emplace(thread, ranges);
    return inserted ? EngineResult<bool> {true} : EngineResult<bool> {Failure(EngineStage::Thread, EEXIST)};
  }

  void UnregisterThread(FEXCore::Core::InternalThreadState* thread) {
    std::scoped_lock lock {RangesMutex};
    ExecutableRanges.erase(thread);
  }

  FEXCore::HLE::ExecutableRangeInfo QueryGuestExecutableRange(FEXCore::Core::InternalThreadState* thread,
                                                               uint64_t address) override {
    {
      std::scoped_lock lock {RangesMutex};
      const auto ranges = ExecutableRanges.find(thread);
      if (ranges != ExecutableRanges.end()) {
        for (const auto& range : ranges->second) {
          if (range.Executable && Contains(range, static_cast<std::uintptr_t>(address), 1)) {
            return {range.Begin, range.Size, range.Writable};
          }
        }
      }
    }
    const auto dynamicRange = Bridge.QueryExecutableRange(static_cast<std::uintptr_t>(address));
    if (dynamicRange && dynamicRange->Executable && Contains(*dynamicRange, address, 1)) {
      return {dynamicRange->Begin, dynamicRange->Size, dynamicRange->Writable};
    }
    return {};
  }

  FEXCore::Core::InternalThreadState* ActiveThread() const {
    if (ActiveInvocation == nullptr || ActiveInvocation->Owner != this) return nullptr;
    return ActiveInvocation->Thread;
  }

  const std::optional<EngineFailure>& ActiveFailure() const {
    static const std::optional<EngineFailure> noFailure;
    if (ActiveInvocation == nullptr || ActiveInvocation->Owner != this) return noFailure;
    return ActiveInvocation->Failure;
  }

  bool IsWritableRange(FEXCore::Core::InternalThreadState* thread, std::uintptr_t address,
                       std::size_t size) {
    std::scoped_lock lock {RangesMutex};
    const auto ranges = ExecutableRanges.find(thread);
    if (ranges == ExecutableRanges.end()) return false;
    return std::ranges::any_of(ranges->second, [&](const GuestExecutionRange& range) {
      return range.Writable && Contains(range, address, size);
    });
  }

  std::optional<FEXCore::ExecutableFileSectionInfo>
  LookupExecutableFileSection(FEXCore::Core::InternalThreadState*, uint64_t address) override {
    return AotLookupSection(address);
  }

  [[nodiscard]] const std::optional<EngineFailure>& FailureResult(const InvocationState& state) const {
    return state.Failure;
  }

  [[nodiscard]] uint64_t Result(const InvocationState& state) const {
    return state.Result;
  }

  [[nodiscard]] bool Invoked(const InvocationState& state) const {
    return state.WasInvoked;
  }

private:
  static thread_local InvocationState* ActiveInvocation;

  GuestBridge& Bridge;
  std::mutex RangesMutex;
  std::unordered_map<FEXCore::Core::InternalThreadState*, std::vector<GuestExecutionRange>> ExecutableRanges;
};

thread_local BridgeSyscallHandler::InvocationState* BridgeSyscallHandler::ActiveInvocation {};

class ExecutableRangeScope final {
public:
  ExecutableRangeScope(BridgeSyscallHandler& handler, FEXCore::Core::InternalThreadState* thread)
    : Handler {handler}
    , Thread {thread} {}

  ExecutableRangeScope(const ExecutableRangeScope&) = delete;
  ExecutableRangeScope& operator=(const ExecutableRangeScope&) = delete;

  ~ExecutableRangeScope() {
    Handler.UnregisterThread(Thread);
  }

private:
  BridgeSyscallHandler& Handler;
  FEXCore::Core::InternalThreadState* Thread;
};

void AppendImmediate(std::vector<uint8_t>& code, uint64_t value) {
  const auto offset = code.size();
  code.resize(offset + sizeof(value));
  std::memcpy(code.data() + offset, &value, sizeof(value));
}

uint64_t DoubleBits(double value) {
  uint64_t bits {};
  std::memcpy(&bits, &value, sizeof(bits));
  return bits;
}

struct GuestCode final {
  std::vector<uint8_t> Bytes;
  size_t CallbackOffset {};
  size_t CallbackReturnOffset {};
  size_t InvalidationOffset {};
  size_t InvalidationImmediateOffset {};
  size_t ThreadOffset {};
};

GuestCode BuildGuestCode() {
  constexpr uint64_t bridgeOperation = 0xB4C4'F001ULL;
  constexpr uint64_t bridgeArgument = 0x1020'3040'5060'7080ULL;

  GuestCode result;
  auto& code = result.Bytes;
  code.insert(code.end(), {0x48, 0xb8}); // mov rax, kAddLeft
  AppendImmediate(code, kAddLeft);
  code.insert(code.end(), {0x48, 0xbb}); // mov rbx, kAddRight
  AppendImmediate(code, kAddRight);
  code.insert(code.end(), {0x48, 0x01, 0xd8}); // add rax, rbx
  code.insert(code.end(), {0x49, 0x89, 0xc0}); // mov r8, rax
  code.insert(code.end(), {0x48, 0xb9}); // mov rcx, kXorLeft
  AppendImmediate(code, kXorLeft);
  code.insert(code.end(), {0x48, 0xba}); // mov rdx, kXorRight
  AppendImmediate(code, kXorRight);
  code.insert(code.end(), {0x48, 0x31, 0xd1}); // xor rcx, rdx
  code.insert(code.end(), {0x49, 0x89, 0xc9}); // mov r9, rcx
  code.insert(code.end(), {0xf2, 0x0f, 0x58, 0xc1}); // addsd xmm0, xmm1

  code.insert(code.end(), {0x48, 0xb8}); // mov rax, bridge operation
  AppendImmediate(code, bridgeOperation);
  code.insert(code.end(), {0x48, 0xbf}); // mov rdi, bridge argument
  AppendImmediate(code, bridgeArgument);
  code.insert(code.end(), {0x0f, 0x05}); // syscall
  code.insert(code.end(), {0x4d, 0x8b, 0x2c, 0x24}); // mov r13, [r12]

  code.push_back(0xe8); // call stack_test
  const size_t callDisplacementOffset = code.size();
  code.resize(code.size() + sizeof(int32_t));
  code.push_back(0xf4); // hlt

  const size_t stackTestOffset = code.size();
  code.insert(code.end(), {0x48, 0xba}); // mov rdx, kStackSentinel
  AppendImmediate(code, kStackSentinel);
  code.push_back(0x52); // push rdx
  code.insert(code.end(), {0x48, 0x8b, 0x34, 0x24}); // mov rsi, [rsp]
  code.push_back(0x5f); // pop rdi
  code.push_back(0xc3); // ret
  const auto displacement = static_cast<int32_t>(stackTestOffset - (callDisplacementOffset + sizeof(int32_t)));
  std::memcpy(code.data() + callDisplacementOffset, &displacement, sizeof(displacement));

  result.CallbackOffset = code.size();
  code.insert(code.end(), {0x48, 0x8d, 0x47, 0x05, 0xc3}); // lea rax, [rdi + 5]; ret
  result.CallbackReturnOffset = code.size();
  code.insert(code.end(), {0x0f, 0x3e}); // FEX CALLBACKRET instruction

  result.InvalidationOffset = code.size();
  code.insert(code.end(), {0x48, 0xb8}); // mov rax, kInvalidationInitial
  result.InvalidationImmediateOffset = code.size();
  AppendImmediate(code, kInvalidationInitial);
  code.push_back(0xf4); // hlt

  result.ThreadOffset = code.size();
  code.insert(code.end(), {0x64, 0x48, 0x8b, 0x04, 0x25, 0x00, 0x00, 0x00, 0x00}); // mov rax, fs:[0]
  code.push_back(0xf4); // hlt
  return result;
}

} // namespace

bool BachataQueryGuestRipSyscall(uint64_t* out_rip, uint64_t* out_syscall) noexcept {
  // Async-signal-safe: only dereferences thread-local pointer + frame struct.
  // ActiveFexExecution is thread_local, set by FexExecutionSignalScope during
  // guest execution. If no FEX thread is active (e.g. crash in host-only init),
  // Context is null and we report unavailable.
  const auto& exec = ActiveFexExecution;
  if (exec.Context == nullptr || exec.Thread == nullptr || exec.Thread->CurrentFrame == nullptr) {
    return false;
  }
  // CurrentFrame->State holds the spilled guest GPRs at the last HLE/JIT boundary.
  // During mid-JIT execution these may be stale (live in SRA host regs), but for a
  // SIGSYS delivered at a host syscall boundary this is the best available view.
  const auto& state = exec.Thread->CurrentFrame->State;
  if (out_rip != nullptr) {
    *out_rip = state.rip;
  }
  if (out_syscall != nullptr) {
    *out_syscall = state.gregs[FEXCore::X86State::REG_RAX];
  }
  return true;
}

void FlushPendingGuestOrbisSignal() noexcept {
  // Called from blocking HLE waits (semaphore/cond) to deliver a queued Orbis
  // guest signal at a safe point on the parked guest thread. Runs the guest
  // handler via nested HandleCallback (never from async-signal context). No-op
  // when nothing is pending or no FEX guest thread is active on this host thread.
  if (ActiveFexExecution.Syscalls != nullptr) {
    ActiveFexExecution.Syscalls->FlushPendingOrbisSignal();
  }
}

bool DeliverGuestOrbisSignal(int orbis_sig, siginfo_t* info, void* rawContext,
                             std::uintptr_t guest_handler) noexcept {
  static_cast<void>(info);
  if (guest_handler == 0) {
    return false;
  }

  // Queue for this thread (SigactionHandler runs on the kill target). It is not
  // safe to run the guest handler from async-signal context (nested
  // HandleCallback re-enters the JIT), so only set Pending here. Delivery happens
  // at the next safe HLE boundary: HandleSyscall for running JIT threads, or the
  // blocking semaphore/cond waits (FlushPendingGuestOrbisSignal) for threads
  // parked in a host futex, e.g. the GC Finalizer during stop-the-world.
  PendingOrbisSignal.Handler = guest_handler;
  PendingOrbisSignal.OrbisSig = orbis_sig;
  PendingOrbisSignal.Pending = true;
  PendingOrbisSignal.HasHostSnapshot = false;
  const bool active = ActiveFexExecution.Thread != nullptr &&
                      ActiveFexExecution.Syscalls != nullptr;

  std::uint64_t host_pc = 0;
  std::uint64_t host_sp = 0;
  bool in_jit = false;

#if defined(__aarch64__)
  if (rawContext != nullptr) {
    const auto* context = reinterpret_cast<const ucontext_t*>(rawContext);
    host_pc = static_cast<std::uint64_t>(context->uc_mcontext.pc);
    host_sp = static_cast<std::uint64_t>(context->uc_mcontext.sp);
    if (ActiveFexExecution.Context != nullptr && ActiveFexExecution.Thread != nullptr) {
      in_jit = ActiveFexExecution.Context->IsAddressInCodeBuffer(
          ActiveFexExecution.Thread, static_cast<std::uintptr_t>(host_pc));
    }
  }
#else
  static_cast<void>(rawContext);
#endif

  std::fprintf(stderr,
               "BACHATA_FEX_SIGNAL defer orbis_sig=%d handler=%#lx active=%d host_pc=%#lx host_sp=%#lx in_jit=%d\n",
               orbis_sig, static_cast<unsigned long>(guest_handler), active ? 1 : 0,
               static_cast<unsigned long>(host_pc), static_cast<unsigned long>(host_sp),
               in_jit ? 1 : 0);

  // Delivery is deferred to a safe HLE boundary. It is never safe to run the
  // guest handler (nested HandleCallback re-enters the JIT) from async-signal
  // context, and diverting the host PC to resume a blocked libc futex proved
  // unrecoverable (nested signal reentrancy → SIGILL). Instead the queued
  // handler runs from HandleSyscall (running JIT threads) or from the blocking
  // semaphore/cond waits via FlushPendingGuestOrbisSignal (threads parked in a
  // host futex, e.g. the GC Finalizer during stop-the-world).
  return true;
}


bool HandleGuestSignal(int signal, siginfo_t* info, void* rawContext) noexcept {
#if defined(__aarch64__)
  if (signal != SIGBUS || info == nullptr || rawContext == nullptr ||
      ActiveFexExecution.Context == nullptr || ActiveFexExecution.Thread == nullptr ||
      ActiveFexExecution.SignalDelegator == nullptr) {
    return false;
  }

  auto* context = reinterpret_cast<ucontext_t*>(rawContext);
  const auto pc = static_cast<std::uintptr_t>(context->uc_mcontext.pc);
  if (!ActiveFexExecution.Context->IsAddressInCodeBuffer(ActiveFexExecution.Thread, pc)) {
    return false;
  }

  auto* registers = reinterpret_cast<std::uint64_t*>(context->uc_mcontext.regs);
  if (info->si_code != BUS_ADRALN) return false;
  const auto adjustment = FEXCore::ArchHelpers::Arm64::HandleUnalignedAccess(
      ActiveFexExecution.Thread,
      FEXCore::ArchHelpers::Arm64::UnalignedHandlerType::HalfBarrier, pc, registers);
  if (!adjustment.has_value()) {
    return false;
  }
  context->uc_mcontext.pc = pc + *adjustment;
  return true;
#else
  static_cast<void>(signal);
  static_cast<void>(info);
  static_cast<void>(rawContext);
  return false;
#endif
}

class GuestEngine::Thread final {
public:
  Thread(std::thread::id owner, GuestExecutionRequest request)
    : Owner {owner}
    , Request {std::move(request)} {}

  std::thread::id Owner;
  GuestExecutionRequest Request;
  FEXCore::Core::InternalThreadState* Native {};
  CallRetStack CallRet;
  GuestSegmentState Segments;
  BridgeSyscallHandler::InvocationState Invocation;
  uint64_t FirstRip {};
  uint64_t LastRip {};
};

class GuestEngine::Impl final {
public:
  explicit Impl(GuestBridge& bridge)
    : Bridge {bridge} {}

  [[nodiscard]] EngineResult<GuestRunResult> Run() {
    if (Context == nullptr || SignalDelegator == nullptr || Syscalls == nullptr) {
      return Failure(EngineStage::Context, EINVAL);
    }
    if (Ran) {
      return Failure(EngineStage::Execute, EALREADY);
    }

    GuestCode guest = BuildGuestCode();
    if (guest.Bytes.size() > PageSize) return Failure(EngineStage::Mapping, E2BIG);
    Mapping code {PageSize, PROT_READ | PROT_WRITE};
    if (!code.IsValid()) return Failure(EngineStage::Mapping, code.Error());
    std::memcpy(code.Get(), guest.Bytes.data(), guest.Bytes.size());
    __builtin___clear_cache(reinterpret_cast<char*>(code.Get()), reinterpret_cast<char*>(code.Get()) + PageSize);
    const auto codeProtection = code.Protect(PROT_READ);
    if (const auto* error = std::get_if<EngineFailure>(&codeProtection)) return *error;

    Mapping stackPage {PageSize, PROT_READ | PROT_WRITE};
    Mapping tlsPage {PageSize, PROT_READ | PROT_WRITE};
    if (!stackPage.IsValid()) return Failure(EngineStage::Mapping, stackPage.Error());
    if (!tlsPage.IsValid()) return Failure(EngineStage::Mapping, tlsPage.Error());
    std::memcpy(tlsPage.Get(), &kThreadSentinelA, sizeof(kThreadSentinelA));

    const uint64_t initialRip = reinterpret_cast<uint64_t>(code.Get());
    CallbackReturnScope callbackReturn {*SignalDelegator, initialRip + guest.CallbackReturnOffset};
    const uint64_t initialRsp = reinterpret_cast<uint64_t>(stackPage.Get()) + PageSize - 16;
    CallRetStack callRetStack;
    if (!callRetStack.IsReserved()) return Failure(EngineStage::Mapping, callRetStack.Error());
    const auto callRetStackProtection = callRetStack.MakeWritable();
    if (const auto* error = std::get_if<EngineFailure>(&callRetStackProtection)) return *error;

    auto* thread = Context->CreateThread(initialRip, initialRsp);
    if (thread == nullptr) return Failure(EngineStage::Thread, ENOMEM);
    ThreadScope threadScope {*Context, thread};
    const std::vector<GuestExecutionRange> ranges {
        {static_cast<std::uintptr_t>(initialRip), PageSize, true, false},
    };
    const auto registered = Syscalls->RegisterThread(thread, ranges);
    if (const auto* failure = std::get_if<EngineFailure>(&registered)) return *failure;
    ExecutableRangeScope rangeScope {*Syscalls, thread};
    BridgeSyscallHandler::InvocationState invocation;
    BridgeSyscallHandler::InvocationScope invocationScope {*Syscalls, invocation, thread};
    GuestSegmentState segmentState;
    segmentState.Initialize(thread->CurrentFrame->State);
    callRetStack.Initialize(thread);
    thread->CurrentFrame->State.fs_cached = reinterpret_cast<uint64_t>(tlsPage.Get());

    std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> initialXmm {};
    std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> initialYmmHigh {};
    constexpr double fpLeft = 1.5;
    constexpr double fpRight = 2.25;
    const auto fpLeftBits = DoubleBits(fpLeft);
    const auto fpRightBits = DoubleBits(fpRight);
    std::memcpy(&initialXmm[0], &fpLeftBits, sizeof(fpLeftBits));
    std::memcpy(&initialXmm[1], &fpRightBits, sizeof(fpRightBits));
    Context->SetXMMRegistersFromState(thread, initialXmm.data(), HostFeatures.SupportsAVX ? initialYmmHigh.data() : nullptr);

    std::memcpy(static_cast<uint8_t*>(stackPage.Get()) + 1, &kUnalignedSentinel,
                sizeof(kUnalignedSentinel));
    thread->CurrentFrame->State.gregs[FEXCore::X86State::REG_R12] =
        reinterpret_cast<uint64_t>(stackPage.Get()) + 1;
    {
      FexExecutionSignalScope signalScope {*Context, thread, SignalDelegator.get(),
                                           Syscalls.get()};
      Context->ExecuteThread(thread);
    }
    if (Syscalls->FailureResult(invocation)) return *Syscalls->FailureResult(invocation);

    auto& state = thread->CurrentFrame->State;
    GuestRunResult result;
    result.Gpr = state.gregs[FEXCore::X86State::REG_R8] == kAddLeft + kAddRight &&
                 state.gregs[FEXCore::X86State::REG_R9] == (kXorLeft ^ kXorRight) &&
                 state.gregs[FEXCore::X86State::REG_RSI] == kStackSentinel &&
                 state.gregs[FEXCore::X86State::REG_RDI] == kStackSentinel &&
                 state.gregs[FEXCore::X86State::REG_RSP] == initialRsp;
    const auto rflags = Context->ReconstructCompactedEFLAGS(thread, false, nullptr, 0);
    result.Rflags = (rflags & ((1U << 0) | (1U << 1) | (1U << 6) | (1U << 11))) == (1U << 1);
    result.Bridge = Syscalls->Invoked(invocation) && state.gregs[FEXCore::X86State::REG_RAX] == Syscalls->Result(invocation);
    result.Unaligned =
        state.gregs[FEXCore::X86State::REG_R13] == kUnalignedSentinel;

    std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> finalXmm {};
    std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> finalYmmHigh {};
    Context->ReconstructXMMRegisters(thread, finalXmm.data(), HostFeatures.SupportsAVX ? finalYmmHigh.data() : nullptr);
    uint64_t fpResultBits {};
    std::memcpy(&fpResultBits, &finalXmm[0], sizeof(fpResultBits));
    result.Xmm = fpResultBits == DoubleBits(fpLeft + fpRight);
    if (!result.Gpr || !result.Rflags || !result.Xmm || !result.Bridge) {
      return Failure(EngineStage::Execute, EPROTO);
    }

    bool firstThread = false;
    bool secondThread = false;
    std::thread firstHostThread {[&] { firstThread = ExecuteThreadTlsCheck(initialRip + guest.ThreadOffset, kThreadSentinelA); }};
    std::thread secondHostThread {[&] { secondThread = ExecuteThreadTlsCheck(initialRip + guest.ThreadOffset, kThreadSentinelB); }};
    firstHostThread.join();
    secondHostThread.join();
    result.Threads = firstThread && secondThread;
    result.Tls = result.Threads;
    if (!result.Threads) return Failure(EngineStage::Thread, EPROTO);

    state.gregs[FEXCore::X86State::REG_RDI] = kCallbackInput;
    state.gregs[FEXCore::X86State::REG_RSP] = initialRsp;
    {
      FexExecutionSignalScope signalScope {*Context, thread, SignalDelegator.get(),
                                           Syscalls.get()};
      Context->HandleCallback(thread, initialRip + guest.CallbackOffset);
    }
    if (state.gregs[FEXCore::X86State::REG_RAX] != kCallbackInput + 5 || state.gregs[FEXCore::X86State::REG_RSP] != initialRsp) {
      return Failure(EngineStage::Execute, EPROTO);
    }

    const uint64_t invalidationRip = initialRip + guest.InvalidationOffset;
    state.rip = invalidationRip;
    state.gregs[FEXCore::X86State::REG_RSP] = initialRsp;
    {
      FexExecutionSignalScope signalScope {*Context, thread, SignalDelegator.get(),
                                           Syscalls.get()};
      Context->ExecuteThread(thread);
    }
    if (state.gregs[FEXCore::X86State::REG_RAX] != kInvalidationInitial) return Failure(EngineStage::Invalidate, EPROTO);

    auto* invalidationImmediate = static_cast<uint8_t*>(code.Get()) + guest.InvalidationImmediateOffset;
    {
      std::scoped_lock codeInvalidationLock {Context->GetCodeInvalidationMutex()};
      const auto writable = code.Protect(PROT_READ | PROT_WRITE);
      if (const auto* error = std::get_if<EngineFailure>(&writable)) return *error;
      std::memcpy(invalidationImmediate, &kInvalidationUpdated, sizeof(kInvalidationUpdated));
      __builtin___clear_cache(reinterpret_cast<char*>(code.Get()), reinterpret_cast<char*>(code.Get()) + PageSize);
      const auto executable = code.Protect(PROT_READ);
      if (const auto* error = std::get_if<EngineFailure>(&executable)) return *error;
      Context->InvalidateCodeBuffersCodeRange(invalidationRip, 11);
      Context->InvalidateThreadCachedCodeRange(thread, invalidationRip, 11);
    }
    state.rip = invalidationRip;
    state.gregs[FEXCore::X86State::REG_RSP] = initialRsp;
    {
      FexExecutionSignalScope signalScope {*Context, thread, SignalDelegator.get(),
                                           Syscalls.get()};
      Context->ExecuteThread(thread);
    }
    result.Invalidation = state.gregs[FEXCore::X86State::REG_RAX] == kInvalidationUpdated;
    if (!result.Invalidation) return Failure(EngineStage::Invalidate, EPROTO);

    Ran = true;
    return result;
  }

  [[nodiscard]] EngineResult<bool> Shutdown() {
    {
      std::scoped_lock lock {ThreadsMutex};
      if (!Threads.empty()) {
        return Failure(EngineStage::Teardown, EBUSY);
      }
    }
    if (Context != nullptr) AotDetachContext(*Context);
    Context.reset();
    SignalDelegator.reset();
    Syscalls.reset();
    CallbackReturn.reset();
    FunctionReturn.reset();
    if (ConfigInitialized) {
      const auto configRelease = FexConfigLease::Release();
      if (const auto* failure = std::get_if<EngineFailure>(&configRelease)) return *failure;
      ConfigInitialized = false;
    }
    return true;
  }

  [[nodiscard]] bool ExecuteThreadTlsCheck(uint64_t rip, uint64_t sentinel) {
    Mapping stackPage {PageSize, PROT_READ | PROT_WRITE};
    Mapping tlsPage {PageSize, PROT_READ | PROT_WRITE};
    if (!stackPage.IsValid() || !tlsPage.IsValid()) return false;
    std::memcpy(tlsPage.Get(), &sentinel, sizeof(sentinel));
    CallRetStack callRetStack;
    if (!callRetStack.IsReserved()) return false;
    const auto callRetStackProtection = callRetStack.MakeWritable();
    if (std::holds_alternative<EngineFailure>(callRetStackProtection)) return false;
    const auto initialRsp = reinterpret_cast<uint64_t>(stackPage.Get()) + PageSize - 16;
    auto* thread = Context->CreateThread(rip, initialRsp);
    if (thread == nullptr) return false;
    ThreadScope threadScope {*Context, thread};
    const std::vector<GuestExecutionRange> ranges {
        {static_cast<std::uintptr_t>(rip & ~(PageSize - 1)), PageSize, true, false},
    };
    const auto registered = Syscalls->RegisterThread(thread, ranges);
    if (std::holds_alternative<EngineFailure>(registered)) return false;
    ExecutableRangeScope rangeScope {*Syscalls, thread};
    BridgeSyscallHandler::InvocationState invocation;
    BridgeSyscallHandler::InvocationScope invocationScope {*Syscalls, invocation, thread};
    GuestSegmentState segmentState;
    segmentState.Initialize(thread->CurrentFrame->State);
    callRetStack.Initialize(thread);
    thread->CurrentFrame->State.fs_cached = reinterpret_cast<uint64_t>(tlsPage.Get());
    {
      FexExecutionSignalScope signalScope {*Context, thread, SignalDelegator.get(),
                                           Syscalls.get()};
      Context->ExecuteThread(thread);
    }
    return thread->CurrentFrame->State.gregs[FEXCore::X86State::REG_RAX] == sentinel &&
           thread->CurrentFrame->State.gregs[FEXCore::X86State::REG_RSP] == initialRsp;
  }

  GuestBridge& Bridge;
  FEXCore::HostFeatures HostFeatures {};
  fextl::unique_ptr<FEXCore::Context::Context> Context;
  std::unique_ptr<BridgeSignalDelegator> SignalDelegator;
  std::unique_ptr<BridgeSyscallHandler> Syscalls;
  std::unique_ptr<Mapping> CallbackReturn;
  std::unique_ptr<Mapping> FunctionReturn;
  size_t PageSize {};
  bool ConfigInitialized {};
  bool Ran {};
  std::mutex ThreadsMutex;
  std::unordered_set<Thread*> Threads;
};

GuestEngine::GuestEngine(std::unique_ptr<Impl> impl)
  : ImplState {std::move(impl)} {}

GuestEngine::~GuestEngine() {
  if (ImplState != nullptr && std::holds_alternative<EngineFailure>(Shutdown())) {
    std::abort();
  }
}

EngineResult<std::unique_ptr<GuestEngine>> GuestEngine::Create(GuestBridge& bridge) {
  const auto pageSize = sysconf(_SC_PAGESIZE);
  if (pageSize != kRequiredPageSize) return Failure(EngineStage::Mapping, ENOTSUP);

  auto impl = std::make_unique<Impl>(bridge);
  impl->PageSize = static_cast<size_t>(pageSize);
  const auto configAcquire = FexConfigLease::Acquire();
  if (const auto* failure = std::get_if<EngineFailure>(&configAcquire)) return *failure;
  impl->ConfigInitialized = true;
  const auto fail = [&impl](EngineFailure original) -> EngineResult<std::unique_ptr<GuestEngine>> {
    const auto teardown = impl->Shutdown();
    if (const auto* error = std::get_if<EngineFailure>(&teardown)) return *error;
    return original;
  };

  impl->HostFeatures = FEX::FetchHostFeatures();
  impl->Context = FEXCore::Context::Context::CreateNewContext(impl->HostFeatures);
  if (impl->Context == nullptr) {
    return fail(Failure(EngineStage::Context, ENOMEM));
  }
  impl->FunctionReturn =
      std::make_unique<Mapping>(impl->PageSize, PROT_READ | PROT_WRITE);
  if (!impl->FunctionReturn->IsValid()) {
    return fail(Failure(EngineStage::Mapping, impl->FunctionReturn->Error()));
  }
  *static_cast<uint8_t*>(impl->FunctionReturn->Get()) = 0xf4;
  __builtin___clear_cache(static_cast<char*>(impl->FunctionReturn->Get()),
                          static_cast<char*>(impl->FunctionReturn->Get()) + impl->PageSize);
  const auto functionProtection = impl->FunctionReturn->Protect(PROT_READ | PROT_EXEC);
  if (const auto* failure = std::get_if<EngineFailure>(&functionProtection)) {
    return fail(*failure);
  }

  impl->CallbackReturn =
      std::make_unique<Mapping>(impl->PageSize, PROT_READ | PROT_WRITE);
  if (!impl->CallbackReturn->IsValid()) {
    return fail(Failure(EngineStage::Mapping, impl->CallbackReturn->Error()));
  }
  auto* callbackReturn = static_cast<uint8_t*>(impl->CallbackReturn->Get());
  callbackReturn[0] = 0x0f;
  callbackReturn[1] = 0x3e;
  __builtin___clear_cache(static_cast<char*>(impl->CallbackReturn->Get()),
                          static_cast<char*>(impl->CallbackReturn->Get()) + impl->PageSize);
  const auto callbackProtection = impl->CallbackReturn->Protect(PROT_READ | PROT_EXEC);
  if (const auto* failure = std::get_if<EngineFailure>(&callbackProtection)) {
    return fail(*failure);
  }
  impl->SignalDelegator = std::make_unique<BridgeSignalDelegator>(
      reinterpret_cast<std::uintptr_t>(impl->CallbackReturn->Get()));
  impl->Syscalls = std::make_unique<BridgeSyscallHandler>(impl->Bridge);
  impl->Context->SetSignalDelegator(impl->SignalDelegator.get());
  impl->Context->SetSyscallHandler(impl->Syscalls.get());
  impl->Context->EnableExitOnHLT();
  if (!impl->Context->InitCore()) {
    return fail(Failure(EngineStage::Context, EIO));
  }
  AotAttachContext(*impl->Context, *impl->Syscalls);

  return std::unique_ptr<GuestEngine> {new GuestEngine {std::move(impl)}};
}

EngineResult<GuestRunResult> GuestEngine::RunControlledHarness() {
  if (ImplState == nullptr) return Failure(EngineStage::Teardown, ESHUTDOWN);
  return ImplState->Run();
}

EngineResult<GuestEngine::Thread*> GuestEngine::CreateThread(const GuestExecutionRequest& request) {
  if (ImplState == nullptr || ImplState->Context == nullptr || ImplState->Syscalls == nullptr) {
    return Failure(EngineStage::Teardown, ESHUTDOWN);
  }
  const auto validation = ValidateRequest(request);
  if (const auto* failure = std::get_if<EngineFailure>(&validation)) {
    return *failure;
  }

  auto thread = std::make_unique<Thread>(std::this_thread::get_id(), request);
  if (!thread->CallRet.IsReserved()) {
    return Failure(EngineStage::Mapping, thread->CallRet.Error());
  }
  const auto callRetWritable = thread->CallRet.MakeWritable();
  if (const auto* failure = std::get_if<EngineFailure>(&callRetWritable)) {
    return *failure;
  }

  thread->Native = ImplState->Context->CreateThread(request.Rip, request.Rsp);
  if (thread->Native == nullptr) {
    return Failure(EngineStage::Thread, ENOMEM);
  }

  auto& state = thread->Native->CurrentFrame->State;
  thread->Segments.Initialize(state);
  state.fs_cached = request.FsBase;
  state.gs_cached = request.GsBase;
  thread->CallRet.Initialize(thread->Native);
  state.rip = request.Rip;
  std::copy(request.Gpr.begin(), request.Gpr.end(), std::begin(state.gregs));
  state.gregs[FEXCore::X86State::REG_RSP] = request.Rsp;
  ImplState->Context->SetFlagsFromCompactedEFLAGS(thread->Native, static_cast<uint32_t>(request.Rflags));

  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> xmm {};
  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> ymmHigh {};
  static_assert(std::tuple_size_v<decltype(request.Xmm)> == FEXCore::Core::CPUState::NUM_XMMS);
  for (size_t index = 0; index < xmm.size(); ++index) {
    std::memcpy(&xmm[index], request.Xmm[index].data(), sizeof(xmm[index]));
  }
  ImplState->Context->SetXMMRegistersFromState(thread->Native, xmm.data(),
                                               ImplState->HostFeatures.SupportsAVX ? ymmHigh.data() : nullptr);
  thread->FirstRip = request.Rip;
  const auto registration = ImplState->Syscalls->RegisterThread(thread->Native, request.MappedRanges);
  if (const auto* failure = std::get_if<EngineFailure>(&registration)) {
    ImplState->Context->DestroyThread(thread->Native);
    thread->Native = nullptr;
    return *failure;
  }
  {
    std::scoped_lock lock {ImplState->ThreadsMutex};
    const auto [_, inserted] = ImplState->Threads.insert(thread.get());
    if (!inserted) {
      ImplState->Syscalls->UnregisterThread(thread->Native);
      ImplState->Context->DestroyThread(thread->Native);
      thread->Native = nullptr;
      return Failure(EngineStage::Thread, EEXIST);
    }
  }
  return thread.release();
}

EngineResult<GuestExecutionState> GuestEngine::Run(Thread& thread) {
  if (ImplState == nullptr || ImplState->Context == nullptr || thread.Native == nullptr) {
    return Failure(EngineStage::Teardown, ESHUTDOWN);
  }
  {
    std::scoped_lock lock {ImplState->ThreadsMutex};
    if (!ImplState->Threads.contains(&thread) || thread.Owner != std::this_thread::get_id()) {
      return Failure(EngineStage::Thread, EPERM);
    }
  }

  BridgeSyscallHandler::InvocationScope invocationScope {*ImplState->Syscalls, thread.Invocation,
                                                          thread.Native};
  {
    FexExecutionSignalScope signalScope {*ImplState->Context, thread.Native,
                                         ImplState->SignalDelegator.get(),
                                         ImplState->Syscalls.get()};
    ImplState->Context->ExecuteThread(thread.Native);
  }
  if (ImplState->Syscalls->FailureResult(thread.Invocation)) {
    return *ImplState->Syscalls->FailureResult(thread.Invocation);
  }

  const auto& frame = thread.Native->CurrentFrame->State;
  GuestExecutionState result;
  result.FirstRip = thread.FirstRip;
  result.Rip = frame.rip;
  result.Rsp = frame.gregs[FEXCore::X86State::REG_RSP];
  std::copy(std::begin(frame.gregs), std::end(frame.gregs), result.Gpr.begin());
  result.Rflags = ImplState->Context->ReconstructCompactedEFLAGS(thread.Native, false, nullptr, 0);
  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> xmm {};
  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> ymmHigh {};
  ImplState->Context->ReconstructXMMRegisters(thread.Native, xmm.data(),
                                               ImplState->HostFeatures.SupportsAVX ? ymmHigh.data() : nullptr);
  for (size_t index = 0; index < xmm.size(); ++index) {
    std::memcpy(result.Xmm[index].data(), &xmm[index], sizeof(xmm[index]));
  }
  thread.LastRip = result.Rip;
  result.LastRip = thread.LastRip;
  // This Phase-1 context exits only because EnableExitOnHLT() is active.
  result.StopReason = GuestStopReason::Halted;
  return result;
}

EngineResult<GuestExecutionState> GuestEngine::CallGuest(
    std::uintptr_t rip, std::span<const std::uint64_t> arguments) {
  if (ImplState == nullptr || ImplState->Context == nullptr || ImplState->Syscalls == nullptr) {
    return Failure(EngineStage::Teardown, ESHUTDOWN);
  }
  auto* thread = ImplState->Syscalls->ActiveThread();
  if (thread == nullptr) return Failure(EngineStage::Thread, ENXIO);
  const auto executable = ImplState->Syscalls->QueryGuestExecutableRange(thread, rip);
  if (executable.Size == 0) return Failure(EngineStage::Mapping, EFAULT);
  if (arguments.size() > 7) return Failure(EngineStage::Request, E2BIG);

  auto& frame = thread->CurrentFrame->State;
  constexpr std::array<size_t, 6> argumentRegisters {
      FEXCore::X86State::REG_RDI, FEXCore::X86State::REG_RSI, FEXCore::X86State::REG_RDX,
      FEXCore::X86State::REG_RCX, FEXCore::X86State::REG_R8, FEXCore::X86State::REG_R9,
  };
  const auto registerCount = std::min(arguments.size(), argumentRegisters.size());
  for (size_t index = 0; index < registerCount; ++index) {
    frame.gregs[argumentRegisters[index]] = arguments[index];
  }
  if (arguments.size() == 7) {
    const auto rsp = frame.gregs[FEXCore::X86State::REG_RSP];
    if (rsp < sizeof(uint64_t) ||
        !ImplState->Syscalls->IsWritableRange(thread, rsp - sizeof(uint64_t),
                                               sizeof(uint64_t))) {
      return Failure(EngineStage::Mapping, EFAULT);
    }
    std::memcpy(reinterpret_cast<void*>(rsp - sizeof(uint64_t)), &arguments[6],
                sizeof(uint64_t));
  }

  BridgeSyscallHandler::InvocationState invocation;
  BridgeSyscallHandler::InvocationScope invocationScope {*ImplState->Syscalls, invocation, thread};
  {
    FexExecutionSignalScope signalScope {*ImplState->Context, thread,
                                         ImplState->SignalDelegator.get(),
                                         ImplState->Syscalls.get()};
    ImplState->Context->HandleCallback(thread, rip);
  }
  if (ImplState->Syscalls->FailureResult(invocation)) {
    return *ImplState->Syscalls->FailureResult(invocation);
  }
  if (ImplState->Syscalls->ActiveThread() != thread) {
    return Failure(EngineStage::Thread, EFAULT);
  }

  GuestExecutionState result;
  result.FirstRip = rip;
  result.Rip = frame.rip;
  result.LastRip = frame.rip;
  result.Rsp = frame.gregs[FEXCore::X86State::REG_RSP];
  std::copy(std::begin(frame.gregs), std::end(frame.gregs), result.Gpr.begin());
  result.Rflags = ImplState->Context->ReconstructCompactedEFLAGS(thread, false, nullptr, 0);
  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> xmm {};
  std::array<__uint128_t, FEXCore::Core::CPUState::NUM_XMMS> ymmHigh {};
  ImplState->Context->ReconstructXMMRegisters(
      thread, xmm.data(), ImplState->HostFeatures.SupportsAVX ? ymmHigh.data() : nullptr);
  for (size_t index = 0; index < xmm.size(); ++index) {
    std::memcpy(result.Xmm[index].data(), &xmm[index], sizeof(xmm[index]));
  }
  result.StopReason = GuestStopReason::Returned;
  return result;
}

EngineResult<bool> GuestEngine::Invalidate(Thread& thread, std::uintptr_t begin, std::size_t size) {
  if (ImplState == nullptr || ImplState->Context == nullptr || thread.Native == nullptr) {
    return Failure(EngineStage::Teardown, ESHUTDOWN);
  }
  {
    std::scoped_lock lock {ImplState->ThreadsMutex};
    if (!ImplState->Threads.contains(&thread) || thread.Owner != std::this_thread::get_id()) {
      return Failure(EngineStage::Thread, EPERM);
    }
  }
  if (begin == 0 || size == 0 || begin % kRequiredPageSize != 0 || size % kRequiredPageSize != 0) {
    return Failure(EngineStage::Request, EINVAL);
  }
  const auto executable = std::any_of(thread.Request.MappedRanges.begin(), thread.Request.MappedRanges.end(),
                                      [begin, size](const GuestExecutionRange& range) {
                                        return range.Executable && !range.Writable && Contains(range, begin, size);
                                      });
  if (!executable) {
    return Failure(EngineStage::Invalidate, EFAULT);
  }

  std::scoped_lock lock {ImplState->Context->GetCodeInvalidationMutex()};
  ImplState->Context->InvalidateCodeBuffersCodeRange(begin, size);
  ImplState->Context->InvalidateThreadCachedCodeRange(thread.Native, begin, size);
  return true;
}

EngineResult<bool> GuestEngine::DestroyThread(Thread*& thread) {
  if (ImplState == nullptr || ImplState->Context == nullptr || thread == nullptr || thread->Native == nullptr) {
    return Failure(EngineStage::Teardown, ESHUTDOWN);
  }
  {
    std::scoped_lock lock {ImplState->ThreadsMutex};
    if (!ImplState->Threads.contains(thread) || thread->Owner != std::this_thread::get_id()) {
      return Failure(EngineStage::Thread, EPERM);
    }
  }
  ImplState->Syscalls->UnregisterThread(thread->Native);
  ImplState->Context->DestroyThread(thread->Native);
  thread->Native = nullptr;
  {
    std::scoped_lock lock {ImplState->ThreadsMutex};
    ImplState->Threads.erase(thread);
  }
  delete thread;
  thread = nullptr;
  return true;
}

EngineResult<bool> GuestEngine::Shutdown() {
  if (ImplState == nullptr) return true;
  auto result = ImplState->Shutdown();
  if (std::holds_alternative<bool>(result)) {
    ImplState.reset();
  }
  return result;
}

std::uintptr_t GuestEngine::ReturnAddress() const {
  if (ImplState == nullptr || ImplState->FunctionReturn == nullptr) return 0;
  return reinterpret_cast<std::uintptr_t>(ImplState->FunctionReturn->Get());
}

GuestExecutionRange GuestEngine::ReturnRange() const {
  if (ImplState == nullptr || ImplState->FunctionReturn == nullptr) return {};
  return {reinterpret_cast<std::uintptr_t>(ImplState->FunctionReturn->Get()),
          ImplState->PageSize, true, false};
}

GuestExecutionRange GuestEngine::CallbackReturnRange() const {
  if (ImplState == nullptr || ImplState->CallbackReturn == nullptr) return {};
  return {reinterpret_cast<std::uintptr_t>(ImplState->CallbackReturn->Get()),
          ImplState->PageSize, true, false};
}

void AotRegisterModule(AotModuleInfo info) {
  auto& aot = Aot();
  auto module = std::make_unique<AotModuleState>();
  module->Name = std::move(info.Name);
  module->Base = info.Base;
  module->Size = info.Size;
  module->CodeRanges = std::move(info.CodeRanges);
  module->FunctionOffsets = std::move(info.FunctionOffsets);
  module->Info.FileId = info.FileId;
  module->Info.Filename = fextl::string {module->Name.c_str()};
  for (const auto& [offset, relative] : info.Relocations) {
    module->Info.Relocations[offset] =
        relative ? FEXCore::GuestRelocationType::Rel64 : FEXCore::GuestRelocationType::Skip;
  }
  module->Section.emplace(FEXCore::ExecutableFileSectionInfo {
      module->Info, module->Base, module->Base, module->Base + module->Size});

  AotModuleState* added {};
  FEXCore::Context::Context* context {};
  {
    std::unique_lock lock {aot.Mutex};
    auto& slot = aot.Modules[module->Base];
    slot = std::move(module);
    added = slot.get();
    context = aot.Context;
  }
  if (context == nullptr) return;
  // Same order as FEX's compile path (code invalidation mutex, then the registry), which looks
  // modules up while holding the invalidation mutex.
  std::scoped_lock invalidation {context->GetCodeInvalidationMutex()};
  std::unique_lock lock {aot.Mutex};
  if (aot.Context == context) AotLoadModuleCaches(*added, *context);
}

void AotUnregisterModule(std::uintptr_t base) {
  auto& aot = Aot();
  std::unique_lock lock {aot.Mutex};
  aot.Modules.erase(base);
}

bool AotGenerating() noexcept {
  AotConfigure();
  return Aot().Generate;
}

bool HandleCodeCacheFault(void* address) noexcept {
  auto& aot = Aot();
  if (!aot.HasCaches.load(std::memory_order_acquire)) return false;
  const auto fault = reinterpret_cast<std::uintptr_t>(address);
  std::shared_lock lock {aot.Mutex};
  if (aot.Context == nullptr) return false;
  for (auto& [_, module] : aot.Modules) {
    for (auto& entry : module->Caches) {
      auto& code = *entry->Cache;
      const auto begin = reinterpret_cast<std::uintptr_t>(code.CodeBuffer.data());
      if (fault < begin || fault >= begin + code.CodeBuffer.size_bytes()) continue;
      std::scoped_lock finalize {aot.FinalizeMutex};
      // Load the not-yet-loaded pages around the fault together (up to 256 KB): one fault and
      // one mapping per group instead of per 4 KB page, which kept the core busy and split the
      // code into thousands of separate mappings.
      constexpr size_t Window = 64;
      const size_t page = (fault - begin) / FEXCore::Utils::FEX_PAGE_SIZE;
      const size_t pages = code.NumPages();
      size_t first = page;
      size_t last = page + 1;
      while (first > 0 && page - first < Window / 2 && !code.LoadedPages[first - 1]) --first;
      while (last < pages && last - first < Window && !code.LoadedPages[last]) ++last;
      auto range = aot.Context->GetCodeCache().SelectCodeRangeToFinalize(code, first, last);
      if (!range.empty()) aot.Context->GetCodeCache().FinalizeCodePages(code, range);
      return true;
    }
  }
  return false;
}

int AotGenerate() {
  auto& aot = Aot();
  // FEX looks modules up (AotLookupSection) while compiling, so the registry lock is only held
  // to take this snapshot. Nothing unloads modules while generating.
  std::vector<AotModuleState*> modules;
  FEXCore::Context::Context* contextPtr {};
  BridgeSyscallHandler* syscalls {};
  {
    std::shared_lock lock {aot.Mutex};
    contextPtr = aot.Context;
    syscalls = aot.Syscalls;
    for (auto& [_, module] : aot.Modules) modules.push_back(module.get());
  }
  if (!aot.Generate || contextPtr == nullptr || syscalls == nullptr) {
    std::fprintf(stderr, "POCKETOBERON_AOT error=not_ready\n");
    return 1;
  }
  auto& context = *contextPtr;

  // Blocks that earlier play sessions still had to translate, per module.
  std::map<std::uint64_t, std::set<std::uint64_t>> recorded;
  for (const auto& name : AotListDir(aot.Dir)) {
    if (!name.starts_with("codemap-") || !name.ends_with(".bin")) continue;
    std::ifstream file {aot.Dir + "/" + name, std::ios::binary};
    for (auto& [fileId, contents] : FEXCore::CodeMap::ParseCodeMap(file)) {
      recorded[fileId].insert(contents.Blocks.begin(), contents.Blocks.end());
    }
  }

  context.GetCodeCache().InitiateCacheGeneration();
  auto* thread = context.CreateThread(0, 0);
  if (thread == nullptr) return 1;
  ThreadScope threadScope {context, thread};
  GuestSegmentState segments;
  segments.Initialize(thread->CurrentFrame->State);
  std::vector<GuestExecutionRange> ranges;
  for (const auto* module : modules) {
    ranges.insert(ranges.end(), module->CodeRanges.begin(), module->CodeRanges.end());
  }
  if (std::holds_alternative<EngineFailure>(syscalls->RegisterThread(thread, ranges))) return 1;
  ExecutableRangeScope rangeScope {*syscalls, thread};

  const uint64_t maxInst = std::max<int64_t>(1, FEXCore::Config::Get_MAXINST());
  int failures = 0;
  // Progress counts every address to translate: known functions plus recorded blocks.
  size_t totalFunctions = 0;
  for (const auto* module : modules) {
    std::set<std::uint64_t> all {module->FunctionOffsets.begin(), module->FunctionOffsets.end()};
    if (auto it = recorded.find(module->Info.FileId); it != recorded.end()) {
      all.insert(it->second.begin(), it->second.end());
    }
    totalFunctions += all.size();
  }
  size_t doneFunctions = 0;

  for (auto* modulePtr : modules) {
    auto& module = *modulePtr;
    std::set<std::uint64_t> offsets {module.FunctionOffsets.begin(), module.FunctionOffsets.end()};
    size_t fromCodeMap = 0;
    if (auto it = recorded.find(module.Info.FileId); it != recorded.end()) {
      for (auto offset : it->second) fromCodeMap += offsets.insert(offset).second ? 1 : 0;
    }
    const auto inCode = [&](std::uintptr_t address) {
      return std::ranges::any_of(module.CodeRanges,
                                 [&](const auto& range) { return Contains(range, address, 1); });
    };

    // Old caches of this module (any version) are replaced.
    for (const auto& name : AotListDir(aot.Dir)) {
      if (name.starts_with(module.Name + "-") && name.ends_with(".fxc")) {
        unlink((aot.Dir + "/" + name).c_str());
      }
    }

    size_t chunk = 0;
    size_t inChunk = 0;
    size_t compiled = 0;
    size_t skipped = 0;
    const auto save = [&]() -> bool {
      const auto path = aot.Dir + "/" + AotCachePrefix(module) + std::to_string(chunk) + ".fxc";
      const auto temp = path + ".new";
      const int fd = open(temp.c_str(), O_CREAT | O_TRUNC | O_WRONLY | O_CLOEXEC, 0600);
      if (fd < 0) return false;
      const bool ok = context.GetCodeCache().SaveData(*thread, fd, *module.Section, 0);
      const bool closed = close(fd) == 0;
      if (!ok || !closed || rename(temp.c_str(), path.c_str()) != 0) {
        unlink(temp.c_str());
        return false;
      }
      return true;
    };

    std::fprintf(stderr, "POCKETOBERON_AOT generate module=%s functions=%zu from_codemap=%zu\n",
                 module.Name.c_str(), module.FunctionOffsets.size(), fromCodeMap);
    context.ClearCodeCache(thread, true);
    for (auto offset : offsets) {
      const auto rip = module.Base + offset;
      ++doneFunctions;
      if (!inCode(rip) || !context.CheckIfBlockIsCacheable(*thread, rip, maxInst)) {
        ++skipped;
        continue;
      }
      context.CompileRIP(thread, rip);
      ++compiled;
      ++inChunk;
      size_t used = 0;
      size_t usable = 0;
      context.GetCodeBufferUsage(&used, &usable);
      if (used > usable / 4 * 3) {
        if (!save()) ++failures;
        ++chunk;
        inChunk = 0;
        context.ClearCodeCache(thread, true);
      }
      if (doneFunctions % 2000 == 0) {
        std::fprintf(stderr, "POCKETOBERON_AOT progress done=%zu total=%zu\n", doneFunctions,
                     totalFunctions);
      }
    }
    if (inChunk != 0) {
      if (!save()) ++failures;
      ++chunk;
    }
    context.ClearCodeCache(thread, true);
    std::fprintf(stderr,
                 "POCKETOBERON_AOT generated module=%s compiled=%zu skipped=%zu files=%zu\n",
                 module.Name.c_str(), compiled, skipped, chunk);
  }
  std::fprintf(stderr, "POCKETOBERON_AOT done failures=%d\n", failures);
  return failures == 0 ? 0 : 1;
}

} // namespace Core::Fex
