# MuseDive setup relay for macOS

Pair MuseDive and Muse on one Android phone. The Mac is needed only during registration.
Download and extract the [source archive](https://github.com/notef-neighbor/musedive-android/releases) for your APK version or clone this repository. Keep the files in this folder together.

1. Use a trusted Mac with Bluetooth, Xcode Command Line Tools and Android SDK Platform Tools.
   Connect the phone by USB. Enable USB debugging in Developer options and authorize this Mac.
   Use a private location. The community pairing protocol trusts the first Bluetooth client.
2. Open `start.command` in Finder, or run `./mac-relay/start.command` from the project root.
   If ANDROID_SERIAL is unset, enter the phone serial number from About phone. Allow Bluetooth
   for Terminal when prompted. No SDK token belongs in Terminal.
3. On Android, open MuseDive → Pair with Muse → Use Muse on this phone. Copy an SDK token
   from [Muse Gadgets](https://gadgets.muse.ai/settings/sdk-tokens), then tap **Paste and start**.
4. Once advertising, switch to Muse on this phone, enable community devices under Devices
   and add **MG-mac**. If prompted for Wi-Fi, choose **Use current connection**.
   Return to MuseDive and check the VM name. Cancel immediately if you did not initiate the connection.
5. Wait for the relay to exit, unplug USB, and turn off USB debugging if enabled for this setup.
   Start the link from MuseDive if it was not running. A new pairing never overwrites an existing one.

The Mac publishes the BLE service and forwards packets through a temporary ADB forward.
It never receives the SDK token as a command-line argument or writes a pairing file.
Android handles the encrypted setup, verifies the device credentials against Muse and
stores them using Android Keystore. The Mac waits up to five minutes. Android keeps setup in the foreground for up to 150 seconds, with a
three-minute socket read timeout. After cancellation or disconnect restart both sides.

## Emulator probe

With the debug APK and its test APK installed on emulator-5556, run in separate terminals:

```sh
adb -s emulator-5556 shell am instrument -w -e class gg.neighbor.musedive.MacRelayTest#hostDiscovery -e macRelay true gg.neighbor.musedive.test/androidx.test.runner.AndroidJUnitRunner
ANDROID_SERIAL=emulator-5556 ./mac-relay/start.command --probe
```

The probe uses a fake token, requests only device info and does not turn on Bluetooth.
