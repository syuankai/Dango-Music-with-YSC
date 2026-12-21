# Repo restructure plan

- `minecraft-style/` — current native-UI version (v4.0.0 line)
  Move here: src/, build.gradle, gradle.properties, settings.gradle,
  gradlew, gradlew.bat, gradle/
- Root — new Dango-UI version (their UI framework, our
  YouTube + Spotify + SoundCloud logic), branch `dango-ui`
- GitHub Actions: build both modules; release logic unchanged
  (tag v* publishes the native version; dango-ui builds as artifact)

Manual step needed (Muse's GitHub app cannot move/delete files):
git mv the files above into minecraft-style/ and push.
