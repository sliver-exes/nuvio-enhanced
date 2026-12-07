# Vendored icons

The Kotlin files under this directory (except this notice) are copied unchanged
from `org.jetbrains.compose.material:material-icons-extended:1.7.3`
(sources jar, commonMain), originally from AndroidX Compose Material Icons,
Copyright 2024 The Android Open Source Project, licensed under the Apache License,
Version 2.0 (http://www.apache.org/licenses/LICENSE-2.0). The headers in each file are kept.

Only the icons the app uses are included. The full artifact holds about 11,000 icons,
which made the Kotlin/Native release link too heavy for the hosted iOS runner.
Package and property names are the same, so imports are unchanged.

To add more icons: `tools/add-icon.sh Filled.Download Rounded.Share AutoMirrored.Rounded.Backspace`
(fetches the 1.7.3 sources jar, copies the named files unchanged, refuses unknown names).
Icons already in material-icons-core need no vendoring.
