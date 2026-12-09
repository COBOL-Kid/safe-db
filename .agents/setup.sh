#!/usr/bin/env bash
set -euo pipefail

# Install JDK 25 (required by jvmToolchain(25)) and Linux headless GUI harness dependencies.
packages=(openjdk-25-jdk xvfb xdotool imagemagick openbox)
missing=()
for pkg in "${packages[@]}"; do
  if ! dpkg -s "$pkg" >/dev/null 2>&1; then
    missing+=("$pkg")
  fi
done
if ((${#missing[@]} > 0)); then
  sudo apt-get update -qq
  sudo DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "${missing[@]}"
fi

# Persist JAVA_HOME for non-interactive shells invoked via BASH_ENV.
jdk25_home="$(find /usr/lib/jvm -maxdepth 1 -type d -name 'java-25-openjdk-*' | head -n 1)"
if [[ -z "$jdk25_home" || ! -x "$jdk25_home/bin/java" ]]; then
  echo "Expected JDK 25 under /usr/lib/jvm/java-25-openjdk-*" >&2
  exit 1
fi

touch "$HOME/.bashrc"
sed -i '/case \$- in/,/esac/d' "$HOME/.bashrc" 2>/dev/null || true
grep -qxF "export JAVA_HOME=$jdk25_home" "$HOME/.bashrc" || echo "export JAVA_HOME=$jdk25_home" >> "$HOME/.bashrc"
grep -qxF 'export PATH="$JAVA_HOME/bin:$PATH"' "$HOME/.bashrc" || echo 'export PATH="$JAVA_HOME/bin:$PATH"' >> "$HOME/.bashrc"

export JAVA_HOME="$jdk25_home"
export PATH="$JAVA_HOME/bin:$PATH"

# Route Maven Central through Google's mirror to avoid HTTP 429 rate limits on shared cloud IPs.
mkdir -p "$HOME/.gradle/init.d"
cat <<'EOF' > "$HOME/.gradle/init.d/maven-central-mirror.gradle"
def mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2"

def rewriteMavenCentral = { RepositoryHandler repos ->
    repos.all { ArtifactRepository repo ->
        if (repo instanceof MavenArtifactRepository) {
            def url = repo.url?.toString()
            if (url != null && (
                url.startsWith("https://repo.maven.apache.org/maven2") ||
                url.startsWith("https://repo1.maven.org/maven2") ||
                url.startsWith("http://repo.maven.apache.org/maven2") ||
                url.startsWith("http://repo1.maven.org/maven2")
            )) {
                repo.url = URI.create(mirrorUrl)
            }
        }
    }
}

def prependMirror = { RepositoryHandler repos ->
    def hasMirrorFirst = !repos.isEmpty() &&
        (repos.first() instanceof MavenArtifactRepository) &&
        repos.first().url?.toString() == mirrorUrl
    if (!hasMirrorFirst) {
        def mirror = repos.maven {
            name = "GoogleMavenCentralMirror"
            url = URI.create(mirrorUrl)
        }
        repos.remove(mirror)
        repos.addFirst(mirror)
    }
}

gradle.beforeSettings { Settings settings ->
    rewriteMavenCentral(settings.pluginManagement.repositories)
    rewriteMavenCentral(settings.dependencyResolutionManagement.repositories)
}

gradle.settingsEvaluated { Settings settings ->
    // Adding to an empty pluginManagement.repositories suppresses the default Gradle Plugin Portal.
    if (settings.pluginManagement.repositories.isEmpty()) {
        settings.pluginManagement.repositories.gradlePluginPortal()
    }
    prependMirror(settings.pluginManagement.repositories)
    rewriteMavenCentral(settings.pluginManagement.repositories)
    if (!settings.dependencyResolutionManagement.repositories.isEmpty()) {
        prependMirror(settings.dependencyResolutionManagement.repositories)
    }
    rewriteMavenCentral(settings.dependencyResolutionManagement.repositories)
}

gradle.beforeProject { Project project ->
    rewriteMavenCentral(project.buildscript.repositories)
    rewriteMavenCentral(project.repositories)
}

gradle.afterProject { Project project ->
    if (!project.buildscript.repositories.isEmpty()) {
        prependMirror(project.buildscript.repositories)
    }
    if (!project.repositories.isEmpty()) {
        prependMirror(project.repositories)
    }
}
EOF

# Warm Gradle wrapper and compile all source sets so dependencies are cached for the session.
./gradlew \
  compileTestKotlin compileRenderKotlin compileIntegrationTestKotlin \
  :shared:compileTestKotlin :shared:compileIntegrationTestKotlin \
  :mcp:compileTestKotlin :mcp:compileIntegrationTestKotlin
