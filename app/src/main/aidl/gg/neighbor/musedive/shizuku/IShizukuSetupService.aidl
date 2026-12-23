package gg.neighbor.musedive.shizuku;

// Fixed setup actions only. There is deliberately no method that runs a caller-supplied command:
// the Muse gadget link must never become a shell on the owner's phone.
interface IShizukuSetupService {
    void destroy() = 16777114; // Reserved by the Shizuku server.

    // Enables MuseDive's accessibility service, grants its runtime permissions and whitelists it
    // from battery optimisation. Returns "name=ok|fail" pairs separated by ';'.
    String setup(String packageName, String accessibilityComponent) = 1;
}
