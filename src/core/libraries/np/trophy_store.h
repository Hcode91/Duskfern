// SPDX-FileCopyrightText: Copyright 2026 Duskfern contributors
// SPDX-License-Identifier: GPL-2.0-or-later

#pragma once

#include <filesystem>
#include <string>
#include <vector>

/// The trophy files on disk: one set per game (Icons/ and Xml/) and each user's progress file.
namespace Libraries::Np::TrophyStore {

/// Left in a set's Xml folder when only its pictures could be read (no trophy key).
constexpr auto IconsOnlyMarker = "icons_only";

/// Writes TROPCONF.XML and TROP.XML for a set of which only the pictures are known, with numbered
/// names and unknown grades ("U"), so the game's trophies can be tracked without a trophy key.
bool WriteIconsOnlyConfig(const std::filesystem::path& set_dir, const std::vector<int>& ids);

/// Copies the unlocked trophies of an existing progress file onto a new config and saves the
/// result as that progress file.
bool CarryOverUnlocks(const std::filesystem::path& progress, const std::filesystem::path& config);

struct UnlockResult {
    enum class Status { Unlocked, AlreadyUnlocked, NoSuchTrophy, IsPlatinum, Unreadable };
    Status status = Status::Unreadable;
    int platinum_id = -1; ///< Set when this unlock also earned the platinum trophy.
    std::string grade;
};

/// Marks a trophy (and the platinum it completes) as unlocked in a progress file.
UnlockResult Unlock(const std::filesystem::path& progress, int trophy_id,
                    unsigned long long timestamp);

/// The trophy's name in a TROP.XML or TROP_xx.XML file, or an empty string.
std::string NameOf(const std::filesystem::path& names, int trophy_id);

} // namespace Libraries::Np::TrophyStore
