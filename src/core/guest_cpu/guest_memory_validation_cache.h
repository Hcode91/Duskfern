// SPDX-FileCopyrightText: Copyright 2026 shadPS4 Emulator Project
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <limits>

namespace Core::GuestCpu {

class GuestMemoryValidationCache final {
public:
    bool Contains(const void* owner_, std::uint64_t generation_, std::uintptr_t address,
                  std::size_t size, std::uint32_t required_protection) const {
        if (owner_ == nullptr || address == 0 || size == 0 ||
            address > std::numeric_limits<std::uintptr_t>::max() - size ||
            (generation_ & 1) != 0) {
            return false;
        }
        const auto end_address = address + size;
        const auto covers = [&](const Entry& entry) {
            return entry.owner == owner_ && entry.generation == generation_ &&
                   entry.begin <= address && end_address <= entry.end &&
                   (entry.protection & required_protection) == required_protection;
        };
        if (covers(by_address[Slot(address)])) {
            return true;
        }
        for (const auto& entry : entries) {
            if (covers(entry)) {
                return true;
            }
        }
        return false;
    }

    void Store(const void* owner_, std::uint64_t generation_, std::uintptr_t begin_,
               std::uintptr_t end_, std::uint32_t protection_) {
        entries[next_entry] = {owner_, generation_, begin_, end_, protection_};
        next_entry = (next_entry + 1) % entries.size();
    }

    // Also remembers the range for addresses near the one it was looked up for. Games copy
    // between far more mappings than the few most recent ones.
    void Store(const void* owner_, std::uint64_t generation_, std::uintptr_t begin_,
               std::uintptr_t end_, std::uint32_t protection_, std::uintptr_t address) {
        by_address[Slot(address)] = {owner_, generation_, begin_, end_, protection_};
        Store(owner_, generation_, begin_, end_, protection_);
    }

private:
    struct Entry final {
        const void* owner{};
        std::uint64_t generation{};
        std::uintptr_t begin{};
        std::uintptr_t end{};
        std::uint32_t protection{};
    };

    // Neighbouring 64 KB blocks get different slots, and far apart areas do not line up.
    static std::size_t Slot(std::uintptr_t address) {
        const auto block = address >> 16;
        return (block ^ (block >> 8) ^ (block >> 16)) % 256;
    }

    std::array<Entry, 256> by_address{};
    std::array<Entry, 4> entries{};
    std::size_t next_entry{};
};

} // namespace Core::GuestCpu
