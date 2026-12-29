# Agents Documentation

This file documents the project setup, workflows, and important notes for contributors and AI assistants working on the Auris project.

## Project Overview
Auris is a music streaming application (BitChord fork) with various UI implementations including:
- Modern BitChord UI
- Classipod (iPod Classic themed) - **REMOVED**
- Desktop support
- Android native features

## Recent Changes: Classipod Removal
The Classipod feature (iPod Classic emulation with click-wheel navigation and Cover Flow) has been completely removed from the codebase. This involved:

### Files Modified/Deleted:
- **Deleted**: `app/src/main/java/com/music/bitchord/ui/classipod/` directory and all 13 associated Kotlin files
- **Modified**: `AppSettings.kt` - Removed `classipodColorway`, `classipodClicks`, `classipodWheelSteps` StateFlows and their keys
- **Modified**: `MainActivity.kt` - Removed CLASSIPOD conditional block and ClassipodHost call
- **Modified**: `SettingsSheet.kt` - Removed ipod/classipod option from segmented control
- **Modified**: `strings.xml` - Updated references removing Classipod mention
- **Modified**: `README.md` - Removed Classipod from credits/description
- **Deleted**: `tool/check_classipod_parity.py`

### Branch Information:
- Current branch: `test/3.5` (created from `main`/`origin/main`)
- Commits:
  1. `0613d11` - docs: add comprehensive plan and checklist for removing Classipod
  2. `e0e0334` - feat: remove Classipod implementation and related references

## Development Workflow
- All future commits should be documented in English for universal understanding
- Branch naming convention: `feature/description` or `fix/description`
- Checklist format in markdown documents for tracking progress
- Use descriptive commit messages following conventional commits style
- **AI Guideline**: When the developer requests a task, always create a comprehensive plan first with:
  1. Step-by-step breakdown of what needs to be done
  2. Checklist format for tracking progress
  3. Summary at the end of completed work
  4. Commit messages in English describing the changes

## Build Verification
After making changes, run:
```./gradlew assembleDebug```
to ensure no broken references remain in the Kotlin/Compose codebase.

## Optimization for Low RAM Devices
- See `docs/OPTIMIZATION_FOR_LOW_RAM_DEVICES.md` for the plan to optimize Auris for devices with 4-6GB RAM
- This plan includes memory management, UI simplification, performance tuning, battery optimization, and network efficiency strategies
- Follow the checklist format and English documentation standards
