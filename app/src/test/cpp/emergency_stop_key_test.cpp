#include "emergency_stop_key.h"

#include <cassert>

input_event keyEvent(int ms, int value = 1, int code = KEY_VOLUMEDOWN) {
    input_event event{};
    event.type = EV_KEY;
    event.code = code;
    event.value = value;
    event.input_event_sec = ms / 1000;
    event.input_event_usec = (ms % 1000) * 1000;
    return event;
}

int main() {
    EmergencyStopKey key;
    assert(!key.observe(keyEvent(1000)));
    assert(!key.observe(keyEvent(1200, 2))); // Auto-repeat.
    assert(!key.observe(keyEvent(1400, 0))); // Release.
    assert(!key.observe(keyEvent(1500, 1, KEY_VOLUMEUP)));
    assert(!key.observe(keyEvent(1800)));
    assert(key.observe(keyEvent(2500))); // Inclusive 1.5-second boundary.

    EmergencyStopKey slow;
    assert(!slow.observe(keyEvent(1000)));
    assert(!slow.observe(keyEvent(2000)));
    assert(!slow.observe(keyEvent(2501)));
    assert(slow.observe(keyEvent(3500))); // Last three presses now fit.

    EmergencyStopKey newClock;
    assert(!newClock.observe(keyEvent(8000)));
    assert(!newClock.observe(keyEvent(8100)));
    assert(!newClock.observe(keyEvent(1000))); // Clock discontinuity starts a new chord.
    assert(!newClock.observe(keyEvent(1100)));
    assert(newClock.observe(keyEvent(1200)));
}
