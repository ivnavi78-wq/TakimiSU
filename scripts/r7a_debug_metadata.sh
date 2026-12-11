#!/usr/bin/env bash
# AboutLibraries requests this exact POM even on a warm debug-build cache.
set -euo pipefail
base=org/jetbrains/annotations/23.0.0
local_repo="$RUNNER_TEMP/r7a-maven"
mkdir -p "$local_repo/$base"
(
  cd "$local_repo/$base"
  for suffix in pom jar; do
    name="annotations-23.0.0.$suffix"
    curl --fail --silent --show-error --location --max-time 45 \
      "https://maven-central.storage-download.googleapis.com/maven2/$base/$name" --output "$name"
  done
  sha256sum --check <<'SUM'
c9490f655132328df2cfbcfdf743f53fc3916d6c1d10437175a6ca6e3a67771c  annotations-23.0.0.pom
7b0f19724082cbfcbc66e5abea2b9bc92cf08a1ea11e191933ed43801eb3cd05  annotations-23.0.0.jar
SUM
)
cat > "$RUNNER_TEMP/r7a-metadata.init.gradle" <<'GRADLE'
settingsEvaluated { settings ->
    settings.dependencyResolutionManagement.repositories.exclusiveContent {
        forRepository {
            settings.dependencyResolutionManagement.repositories.maven {
                name = "R7aPinnedAnnotations"
                url = new File(System.getenv("RUNNER_TEMP"), "r7a-maven").toURI()
            }
        }
        filter { includeVersion("org.jetbrains", "annotations", "23.0.0") }
    }
}
GRADLE
