// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#include <fstream>
#include <map>
#include <mutex>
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

bool CarryOverUnlocks(const fs::path& progress, const fs::path& config) {
    std::scoped_lock lock{store_mutex};
    pugi::xml_document old_doc;
    pugi::xml_document new_doc;
    if (!new_doc.load_file(config.native().c_str())) {
        return false;
    }
    std::map<int, unsigned long long> unlocked;
    if (old_doc.load_file(progress.native().c_str())) {
        for (const auto& node : old_doc.child("trophyconf").children("trophy")) {
            if (node.attribute("unlockstate").as_bool()) {
                unlocked[IdOf(node)] = node.attribute("timestamp").as_ullong();
            }
        }
    }
    for (auto node : new_doc.child("trophyconf").children("trophy")) {
        if (const auto it = unlocked.find(IdOf(node)); it != unlocked.end()) {
            MarkUnlocked(node, it->second);
        }
    }
    return SaveAtomically(new_doc, progress);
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
        const int platinum_id = IdOf(platinum);
        int needed = 0;
        int missing = 0;
        for (const auto& node : trophies) {
            const bool belongs =
                grades_known ? node.attribute("pid").as_int(-1) == platinum_id : true;
            if (node == platinum || !belongs) {
                continue;
            }
            ++needed;
            missing += node.attribute("unlockstate").as_bool() ? 0 : 1;
        }
        if (needed > 0 && missing == 0) {
            MarkUnlocked(platinum, timestamp);
            result.platinum_id = platinum_id;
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
