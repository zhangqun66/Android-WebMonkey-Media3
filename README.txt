WebMonkey Media3 integration patch

Apply from the root of the Android-WebMonkey-Media3 checkout:
  git apply media3-integration.patch

Changes:
- Adds an in-app Media3 ExoPlayer screen.
- Routes supported ACTION_VIEW video/audio URLs from GM_startIntent to Media3.
- Preserves common Referer, Cookie, User-Agent, Origin and JSON headers extras.
- Leaves non-media intents on the original external-intent path.
- Adds Media3 ExoPlayer/UI 1.5.1 dependencies.

Compatibility:
- Media3 requires Android API 23+, so minSdkVersion is raised from 11 to 23.
