# Classipod Removal Plan

This document describes the step-by-step plan to completely remove the **Classipod** feature from the Auris project (including interface, assets, settings, and references).

## Checklist

- [x] **Step 1: Classipod UI package removal**
  - Removed directory `app/src/main/java/com/music/bitchord/ui/classipod/` and all its files (Hosts, Themes, Clicks, CoverFlow, Browse, Player, etc.)
- [x] **Step 2: Assets and visual/audio resources removal**
  - Removed `tool/check_classipod_parity.py` script
- [x] **Step 3: Settings and preferences removal**
  - Removed `classipodColorway`, `classipodClicks`, `classipodWheelSteps` flows and keys from `AppSettings.kt`
- [x] **Step 4: MainActivity and entry points update**
  - Removed `if (appUi == CLASSIPOD)` block and `ClassipodHost` call from `MainActivity.kt`
- [x] **Step 5: Documentation and auxiliary tools cleanup**
  - Updated `README.md` and `strings.xml` removing Classipod references
- [ ] **Step 6: Final validation and testing**
  - Run build (`./gradlew assembleDebug`) to ensure no broken references remain in Kotlin/Compose code
