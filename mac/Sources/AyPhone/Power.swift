import Foundation

/// Whether the Mac is fully awake, straight from macOS. Sleep notifications aren't enough on
/// their own: a lid closed right after the screens woke can bring no "will sleep" at all, and
/// AyPhone then took the Mac's brief maintenance wakes for being awake, let the phone connect,
/// and the phone's Bluetooth retries woke the Mac again every minute (2 December 2026).
enum Power {
    private typealias CapabilitiesFn = @convention(c) () -> UInt32
    /// IOPMConnectionGetSystemCapabilities (IOKit), which Swift doesn't import.
    private static let capabilities: CapabilitiesFn? = {
        guard let lib = dlopen("/System/Library/Frameworks/IOKit.framework/IOKit", RTLD_NOW),
              let fn = dlsym(lib, "IOPMConnectionGetSystemCapabilities") else { return nil }
        return unsafeBitCast(fn, to: CapabilitiesFn.self)
    }()

    /// Graphics on means a full wake; a maintenance ("dark") wake has the CPU and network only.
    /// (Screens off while the Mac is awake still counts as awake.) Unknown: assume awake.
    static var fullyAwake: Bool {
        guard let caps = capabilities?() else { return true }
        return caps & 0x2 != 0 // kIOPMCapabilityGraphics
    }
}
