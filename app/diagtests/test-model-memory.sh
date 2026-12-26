#!/usr/bin/env bash
# Run with the compiler installed by build/bootstrap.sh, or ECJ_JAR=/path/to/ecj.jar.
set -euo pipefail
cd "$(dirname "$0")/.."
src=src/main/java/ru/luna/bluetts
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
compiler=(java -jar "${ECJ_JAR:-../tools/ecj.jar}" -1.8 -nowarn -proc:none)
"${compiler[@]}" -d "$out/host" diagtests/accelerator-host/*.java \
  "$src"/{IdleScheduler,ModelMemoryPolicy,EngineCrashGuard,SpeechHost,StageTimings,VulkanGuard,PcmPipeline}.java
for suite in IdleUnloadTest RecoveryTest CrashReportTest SafeLaunchTest AcceleratorHostTest; do
  java -cp "$out/host" "ru.luna.bluetts.$suite"
done
mapfile -d '' -t fixtures < <(find diagtests/tts-lifecycle -name '*.java' -print0)
"${compiler[@]}" -d "$out/service" "${fixtures[@]}" "$src"/{BlueService,TtsValidation}.java
java -cp "$out/service" ru.luna.bluetts.ServiceLifecycleTest
