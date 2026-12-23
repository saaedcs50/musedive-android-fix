# Fake Muse

The JVM test fixtures implement the Noise XX responder, Link Control and a loopback REST/WebSocket server.
Only generated test pairings are used. The control endpoints are described in FakeMuseControl.kt.

With a disposable musedive_api35 emulator on port 5556, run
`./gradlew :core:fakeMuse` in one terminal and wait for FAKE_MUSE_READY.
In another terminal with the same JDK, run:

```sh
adb -s emulator-5556 reverse --no-rebind tcp:18556 tcp:18556
ANDROID_SERIAL=emulator-5556 ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.fakeMuse=true
adb -s emulator-5556 reverse --remove tcp:18556
```

Stop the server with Ctrl-C. It also exits after 30 minutes.
Without the argument, the host-dependent test is skipped. The test uses an in-memory
pairing and the app's OkHttp adapters and accessibility dispatcher. It does not start
the foreground service or access the owner's pairing store.
