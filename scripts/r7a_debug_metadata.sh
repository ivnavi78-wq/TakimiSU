#!/usr/bin/env bash
# Keep normal repository filters and dependency verification. CI uses Google's Maven Central mirror
# for the dependency/license graph when Central rate-limits the hosted runner.
set -euo pipefail
cat > "$RUNNER_TEMP/r7a-metadata.init.gradle" <<'GRADLE'
settingsEvaluated { settings ->
    settings.dependencyResolutionManagement.repositories
        .withType(org.gradle.api.artifacts.repositories.MavenArtifactRepository)
        .each { repository ->
            if (repository.url.host in ["repo.maven.apache.org", "repo1.maven.org"]) {
                repository.url = new URI("https://maven-central.storage-download.googleapis.com/maven2/")
            }
        }
}
GRADLE
