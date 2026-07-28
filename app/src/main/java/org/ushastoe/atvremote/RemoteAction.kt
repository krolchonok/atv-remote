package org.ushastoe.atvremote

/**
 * What a button means, independent of how it reaches the TV.
 *
 * The Wi-Fi transport turns these into Android key codes, the Bluetooth one into HID
 * usages, so the remote UI never has to know which is active.
 */
enum class RemoteAction {
    Up,
    Down,
    Left,
    Right,
    Ok,
    Back,
    Home,
    Menu,
    Apps,
    Search,
    Settings,
    Power,
    VolumeUp,
    VolumeDown,
    Mute,
    PlayPause,
    Rewind,
    Forward,
}
