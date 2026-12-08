#pragma once

#include <linux/input.h>

#include <array>
#include <cstdint>

// Use the kernel event timestamps so delayed reads cannot turn three slow presses
// into an emergency chord. Ignore release and autorepeat events.
class EmergencyStopKey {
public:
    bool observe(const input_event& ev) {
        if (ev.type != EV_KEY || ev.code != KEY_VOLUMEDOWN || ev.value != 1) return false;
        const int64_t timeMs = static_cast<int64_t>(ev.input_event_sec) * 1000 +
                               ev.input_event_usec / 1000;
        if (count_ && timeMs < lastMs_) count_ = 0;
        lastMs_ = timeMs;
        const int64_t oldest = times_[next_];
        times_[next_] = timeMs;
        next_ = (next_ + 1) % 2;
        if (count_ < 2) {
            ++count_;
            return false;
        }
        return timeMs - oldest <= 1500;
    }

private:
    std::array<int64_t, 2> times_{};
    int next_ = 0;
    int count_ = 0;
    int64_t lastMs_ = 0;
};
