// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <algorithm>
#include <fstream>
#include <map>
#include <mutex>
#include <set>
#include <string_view>
#include <system_error>
#include <pugixml.hpp>

#include "core/libraries/np/trophy_store.h"

namespace Libraries::Np::TrophyStore {

namespace fs = std::filesystem;

namespace {

std::mutex store_mutex;

/// Leaving a game kills the core, so a progress file is never rewritten in place.
bool SaveAtomically(const pugi::xml_document& doc, const fs::path& path) {
    std::error_code ec;
    fs::create_directories(path.parent_path(), ec);
    auto temp = path;
    temp += ".tmp";
    if (!doc.save_file(temp.native().c_str())) {
        return false;
    }
    fs::rename(temp, path, ec);
    return !ec;
}

void SetAttribute(pugi::xml_node node, const char* name, const std::string& value) {
    auto attribute = node.attribute(name);
    if (attribute.empty()) {
        attribute = node.append_attribute(name);
    }
    attribute.set_value(value.c_str());
}

void MarkUnlocked(pugi::xml_node node, unsigned long long timestamp) {
    SetAttribute(node, "unlockstate", "true");
    SetAttribute(node, "timestamp", std::to_string(timestamp));
}

int IdOf(const pugi::xml_node& node) {
    return node.attribute("id").as_int(-1);
}

std::string_view GradeOf(const pugi::xml_node& node) {
    return node.attribute("ttype").value();
}

/// Whether every trophy that the platinum needs is unlocked. [last] is set to the time of the
/// latest one.
bool IsPlatinumDue(const pugi::xml_document& doc, const pugi::xml_node& platinum, bool grades_known,
                   unsigned long long& last) {
    int needed = 0;
    last = 0;
    for (const auto& node : doc.child("trophyconf").children("trophy")) {
        if (node == platinum ||
            (grades_known && node.attribute("pid").as_int(-1) != IdOf(platinum))) {
            continue;
        }
        if (!node.attribute("unlockstate").as_bool()) {
            return false;
        }
        ++needed;
        last = std::max(last, node.attribute("timestamp").as_ullong());
    }
    return needed > 0;
}

/// Whether a list has every trophy of a set, and nothing else that the set should have.
bool Fits(const pugi::xml_node& list, const std::set<int>& ids) {
    const bool own = list.attribute("own").as_bool();
    std::set<int> listed;
    for (const auto& node : list.children("trophy")) {
        const int id = IdOf(node);
        if (!own && !node.attribute("dlc").as_bool() && !ids.contains(id)) {
            return false;
        }
        listed.insert(id);
    }
    return !ids.empty() && std::ranges::includes(listed, ids);
}

} // namespace

bool WriteIconsOnlyConfig(const fs::path& set_dir, const std::vector<int>& ids) {
    if (ids.empty()) {
        return false;
    }
    pugi::xml_document config;
    pugi::xml_document names;
    auto config_root = config.append_child("trophyconf");
    auto names_root = names.append_child("trophyconf");
    for (const int id : ids) {
        auto entry = config_root.append_child("trophy");
        entry.append_attribute("id") = id;
        entry.append_attribute("hidden") = "no";
        entry.append_attribute("ttype") = "U";
        auto name = names_root.append_child("trophy");
        name.append_attribute("id") = id;
        const auto text = "Trophy " + std::to_string(id + 1);
        name.append_child("name").text().set(text.c_str());
        name.append_child("detail");
    }
    const auto xml = set_dir / "Xml";
    if (!SaveAtomically(config, xml / "TROPCONF.XML") || !SaveAtomically(names, xml / "TROP.XML")) {
        return false;
    }
    std::ofstream marker(xml / IconsOnlyMarker);
    return static_cast<bool>(marker);
}

bool ApplyLists(const fs::path& set_dir, const fs::path& lists) {
    pugi::xml_document lists_doc;
    std::error_code ec;
    if (!fs::exists(lists, ec) || !lists_doc.load_file(lists.native().c_str())) {
        return true;
    }
    const auto config_path = set_dir / "Xml" / "TROPCONF.XML";
    const auto names_path = set_dir / "Xml" / "TROP.XML";
    pugi::xml_document config;
    pugi::xml_document names;
    if (!config.load_file(config_path.native().c_str()) ||
        !names.load_file(names_path.native().c_str())) {
        return false;
    }
    std::set<int> ids;
    for (const auto& node : config.child("trophyconf").children("trophy")) {
        ids.insert(IdOf(node));
    }
    for (const auto& list : lists_doc.child("lists").children("list")) {
        if (!Fits(list, ids)) {
            continue;
        }
        std::map<int, pugi::xml_node> entries;
        for (const auto& entry : list.children("trophy")) {
            entries[IdOf(entry)] = entry;
        }
        bool changed = false;
        const auto set = [&changed](pugi::xml_node node, const char* name, std::string value) {
            if (value != node.attribute(name).value()) {
                SetAttribute(node, name, value);
                changed = true;
            }
        };
        for (auto node : config.child("trophyconf").children("trophy")) {
            const auto& entry = entries.at(IdOf(node));
            set(node, "ttype", entry.attribute("ttype").value());
            set(node, "pid", entry.attribute("pid").value());
        }
        for (auto node : names.child("trophyconf").children("trophy")) {
            const auto entry = entries.find(IdOf(node));
            if (entry == entries.end()) {
                continue;
            }
            for (const char* part : {"name", "detail"}) {
                const char* value = entry->second.attribute(part).value();
                if (std::string_view(value) != node.child(part).text().as_string()) {
                    node.child(part).text().set(value);
                    changed = true;
                }
            }
        }
        return !changed ||
               (SaveAtomically(names, names_path) && SaveAtomically(config, config_path));
    }
    return true;
}

bool UpdateProgress(const fs::path& progress, const fs::path& config) {
    std::scoped_lock lock{store_mutex};
    pugi::xml_document old_doc;
    pugi::xml_document new_doc;
    if (!old_doc.load_file(progress.native().c_str()) ||
        !new_doc.load_file(config.native().c_str())) {
        return false;
    }
    std::map<int, pugi::xml_node> before;
    for (const auto& node : old_doc.child("trophyconf").children("trophy")) {
        before[IdOf(node)] = node;
    }
    bool same = true;
    size_t kept = 0;
    for (auto node : new_doc.child("trophyconf").children("trophy")) {
        const auto it = before.find(IdOf(node));
        if (it == before.end()) {
            same = false;
            continue;
        }
        ++kept;
        same &= GradeOf(node) == GradeOf(it->second) &&
                node.attribute("pid").as_int(-1) == it->second.attribute("pid").as_int(-1);
        if (it->second.attribute("unlockstate").as_bool()) {
            MarkUnlocked(node, it->second.attribute("timestamp").as_ullong());
        }
    }
    if (kept < before.size()) {
        return false;
    }
    return same || SaveAtomically(new_doc, progress);
}

int UnlockDuePlatinum(const fs::path& progress) {
    std::scoped_lock lock{store_mutex};
    pugi::xml_document doc;
    if (!doc.load_file(progress.native().c_str())) {
        return -1;
    }
    for (auto node : doc.child("trophyconf").children("trophy")) {
        unsigned long long last = 0;
        if (GradeOf(node) != "P" || node.attribute("unlockstate").as_bool() ||
            !IsPlatinumDue(doc, node, true, last)) {
            continue;
        }
        MarkUnlocked(node, last);
        return SaveAtomically(doc, progress) ? IdOf(node) : -1;
    }
    return -1;
}

UnlockResult Unlock(const fs::path& progress, int trophy_id, unsigned long long timestamp) {
    using Status = UnlockResult::Status;
    std::scoped_lock lock{store_mutex};
    UnlockResult result;
    pugi::xml_document doc;
    if (!doc.load_file(progress.native().c_str())) {
        return result;
    }

    pugi::xml_node trophy;
    pugi::xml_node platinum;
    pugi::xml_node first;
    bool grades_known = false;
    const auto trophies = doc.child("trophyconf").children("trophy");
    for (const auto& node : trophies) {
        if (IdOf(node) == trophy_id) {
            trophy = node;
        }
        if (IdOf(node) == 0) {
            first = node;
        }
        if (GradeOf(node) == "P") {
            platinum = node;
        }
        grades_known |= GradeOf(node) != "U";
    }
    if (!trophy) {
        result.status = Status::NoSuchTrophy;
        return result;
    }
    result.grade = GradeOf(trophy);
    if (trophy == platinum) {
        result.status = Status::IsPlatinum;
        return result;
    }
    if (trophy.attribute("unlockstate").as_bool()) {
        result.status = Status::AlreadyUnlocked;
        return result;
    }
    MarkUnlocked(trophy, timestamp);
    result.status = Status::Unlocked;

    // The platinum comes with the last trophy that belongs to it; games can't unlock it
    // themselves. Without a trophy key the grades are unknown, but a platinum is always the first
    // trophy of its set, so there the first one is earned once every other one is.
    if (!grades_known) {
        platinum = first;
    }
    if (platinum && platinum != trophy && !platinum.attribute("unlockstate").as_bool()) {
        unsigned long long last = 0;
        if (IsPlatinumDue(doc, platinum, grades_known, last)) {
            MarkUnlocked(platinum, timestamp);
            result.platinum_id = IdOf(platinum);
        }
    }
    if (!SaveAtomically(doc, progress)) {
        return UnlockResult{};
    }
    return result;
}

std::string NameOf(const fs::path& names, int trophy_id) {
    pugi::xml_document doc;
    if (!doc.load_file(names.native().c_str())) {
        return {};
    }
    for (const auto& node : doc.child("trophyconf").children("trophy")) {
        if (IdOf(node) == trophy_id) {
            return node.child("name").text().as_string();
        }
    }
    return {};
}

} // namespace Libraries::Np::TrophyStore
