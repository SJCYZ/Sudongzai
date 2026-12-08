// Root zero-drop multitouch proxy daemon for EndfieldCombatAssist.
//
// Grabs the physical touchscreen exclusively (EVIOCGRAB), clones a uinput virtual
// touchscreen with 16 MT Protocol B slots, forwards real human fingers verbatim on
// low slots (0..9), and merges AI touch injections on high slots (10..15) under
// a single tracking-ID sequence and reference-counted BTN_TOUCH.
//
// Commands are read over STDIN_FILENO pipe (SELinux-safe across Magisk/KernelSU/APatch):
//   - If parent app dies or closes stdin (read == 0 / EPOLLHUP), releases all AI slots,
//     ungrabs physical touchscreen, destroys uinput, and exits cleanly.
//   - Also watches hardware KEY_VOLUMEDOWN (ungrabbed): 3 rapid presses within 1500 ms
//     triggers immediate safe shutdown and ungrab.

#include "emergency_stop_key.h"

#include <linux/input.h>
#include <unordered_map>
#include <linux/uinput.h>
#include <sys/epoll.h>
#include <sys/ioctl.h>

#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <csignal>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <string>
#include <unistd.h>
#include <vector>

namespace {

constexpr int kTotalSlots = 16;
constexpr int kPhysMaxSlots = 10; // slots 0..9 reserved for human fingers
constexpr int kAiSlotBase = 10;   // slots 10..15 reserved for AI injections
constexpr int kAiSlotCount = kTotalSlots - kAiSlotBase;
constexpr const char* kVirtualDeviceName = "EndfieldTouchMixer";

volatile sig_atomic_t g_signal_stop = 0;

void handleSignal(int /* sig */) {
    g_signal_stop = 1;
}

int64_t nowMs() {
    using namespace std::chrono;
    return duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

inline bool testBit(const uint8_t* bits, int bit) {
    return (bits[bit / 8] & (1u << (bit % 8))) != 0;
}

struct AbsBounds {
    int32_t min = 0;
    int32_t max = 1000;
    int32_t fuzz = 0;
    int32_t flat = 0;
    int32_t resolution = 0;
};

struct PhysTouchInfo {
    std::string path;
    std::string name;
    int fd = -1;
    AbsBounds x;
    AbsBounds y;
    AbsBounds major;
    bool hasMajor = false;
    AbsBounds pressure;
    bool hasPressure = false;
};

bool probeTouchDevice(const std::string& path, PhysTouchInfo& out) {
    int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return false;

    char nameBuf[256] = {};
    if (ioctl(fd, EVIOCGNAME(sizeof(nameBuf)), nameBuf) < 0) {
        close(fd);
        return false;
    }
    if (std::string(nameBuf) == kVirtualDeviceName) {
        close(fd);
        return false;
    }

    uint8_t evBits[(EV_MAX + 7) / 8] = {};
    uint8_t absBits[(ABS_MAX + 7) / 8] = {};
    uint8_t propBits[(INPUT_PROP_MAX + 7) / 8] = {};
    if (ioctl(fd, EVIOCGBIT(0, sizeof(evBits)), evBits) < 0 ||
        ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(absBits)), absBits) < 0) {
        close(fd);
        return false;
    }
    ioctl(fd, EVIOCGPROP(sizeof(propBits)), propBits);

    if (!testBit(evBits, EV_ABS) ||
        !testBit(absBits, ABS_MT_POSITION_X) ||
        !testBit(absBits, ABS_MT_POSITION_Y) ||
        !testBit(absBits, ABS_MT_TRACKING_ID) ||
        !testBit(propBits, INPUT_PROP_DIRECT)) {
        close(fd);
        return false;
    }

    auto readAbs = [fd](int code, AbsBounds& dst) -> bool {
        input_absinfo info{};
        if (ioctl(fd, EVIOCGABS(code), &info) < 0) return false;
        dst.min = info.minimum;
        dst.max = info.maximum;
        dst.fuzz = info.fuzz;
        dst.flat = info.flat;
        dst.resolution = info.resolution;
        return dst.max > dst.min;
    };

    if (!readAbs(ABS_MT_POSITION_X, out.x) || !readAbs(ABS_MT_POSITION_Y, out.y)) {
        close(fd);
        return false;
    }
    out.hasMajor = testBit(absBits, ABS_MT_TOUCH_MAJOR) && readAbs(ABS_MT_TOUCH_MAJOR, out.major);
    out.hasPressure = testBit(absBits, ABS_MT_PRESSURE) && readAbs(ABS_MT_PRESSURE, out.pressure);
    out.path = path;
    out.name = nameBuf;
    out.fd = fd;
    return true;
}

std::vector<int> openVolumeKeyDevices(const std::string& excludePath) {
    std::vector<int> fds;
    DIR* dir = opendir("/dev/input");
    if (!dir) return fds;
    while (dirent* ent = readdir(dir)) {
        if (std::strncmp(ent->d_name, "event", 5) != 0) continue;
        std::string path = std::string("/dev/input/") + ent->d_name;
        if (!excludePath.empty() && path == excludePath) continue;
        int fd = open(path.c_str(), O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (fd < 0) continue;
        uint8_t evBits[(EV_MAX + 7) / 8] = {};
        uint8_t keyBits[(KEY_MAX + 7) / 8] = {};
        if (ioctl(fd, EVIOCGBIT(0, sizeof(evBits)), evBits) >= 0 &&
            testBit(evBits, EV_KEY) &&
            ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(keyBits)), keyBits) >= 0 &&
            testBit(keyBits, KEY_VOLUMEDOWN)) {
            int clk = CLOCK_MONOTONIC;
            ioctl(fd, EVIOCSCLOCKID, &clk);
            fds.push_back(fd);
        } else {
            close(fd);
        }
    }
    closedir(dir);
    return fds;
}

bool findPhysicalTouchscreen(const std::string& explicitPath, PhysTouchInfo& out) {
    if (!explicitPath.empty()) {
        return probeTouchDevice(explicitPath, out);
    }
    DIR* dir = opendir("/dev/input");
    if (!dir) return false;
    std::vector<std::string> candidates;
    while (dirent* ent = readdir(dir)) {
        if (std::strncmp(ent->d_name, "event", 5) == 0) {
            candidates.emplace_back(std::string("/dev/input/") + ent->d_name);
        }
    }
    closedir(dir);
    std::sort(candidates.begin(), candidates.end());
    for (const auto& p : candidates) {
        if (probeTouchDevice(p, out)) return true;
    }
    return false;
}

int createUinputTouchDevice(const PhysTouchInfo& phys) {
    int ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (ufd < 0) return -1;

    auto fail = [ufd]() {
        close(ufd);
        return -1;
    };

    if (ioctl(ufd, UI_SET_EVBIT, EV_SYN) < 0 ||
        ioctl(ufd, UI_SET_EVBIT, EV_KEY) < 0 ||
        ioctl(ufd, UI_SET_EVBIT, EV_ABS) < 0 ||
        ioctl(ufd, UI_SET_KEYBIT, BTN_TOUCH) < 0 ||
        ioctl(ufd, UI_SET_KEYBIT, BTN_TOOL_FINGER) < 0 ||
        ioctl(ufd, UI_SET_PROPBIT, INPUT_PROP_DIRECT) < 0) {
        return fail();
    }

    auto setAbs = [ufd](int code, const AbsBounds& b) -> bool {
        if (ioctl(ufd, UI_SET_ABSBIT, code) < 0) return false;
        uinput_abs_setup setup{};
        setup.code = static_cast<uint16_t>(code);
        setup.absinfo.minimum = b.min;
        setup.absinfo.maximum = b.max;
        setup.absinfo.fuzz = b.fuzz;
        setup.absinfo.flat = b.flat;
        setup.absinfo.resolution = b.resolution;
        return ioctl(ufd, UI_ABS_SETUP, &setup) >= 0;
    };

    if (!setAbs(ABS_MT_SLOT, AbsBounds{0, kTotalSlots - 1, 0, 0, 0}) ||
        !setAbs(ABS_MT_TRACKING_ID, AbsBounds{0, 65535, 0, 0, 0}) ||
        !setAbs(ABS_MT_POSITION_X, phys.x) ||
        !setAbs(ABS_MT_POSITION_Y, phys.y)) {
        return fail();
    }
    if (phys.hasMajor && !setAbs(ABS_MT_TOUCH_MAJOR, phys.major)) return fail();
    if (phys.hasPressure && !setAbs(ABS_MT_PRESSURE, phys.pressure)) return fail();

    uinput_setup usetup{};
    usetup.id.bustype = BUS_VIRTUAL;
    usetup.id.vendor = 0x18D1;
    usetup.id.product = 0xEF01;
    usetup.id.version = 1;
    std::snprintf(usetup.name, UINPUT_MAX_NAME_SIZE, "%s", kVirtualDeviceName);

    if (ioctl(ufd, UI_DEV_SETUP, &usetup) < 0 || ioctl(ufd, UI_DEV_CREATE) < 0) {
        return fail();
    }
    return ufd;
}

struct AiSlotState {
    bool active = false;
    int32_t trackingId = -1;
    int32_t x = 0;
    int32_t y = 0;
    int64_t tapReleaseAtMs = 0; // > 0 when auto-release TAP is armed
};

struct PhysSlotState {
    bool active = false;
    int32_t trackingId = -1;
    int32_t rawTrackingId = -1;
    int32_t x = 0;
    int32_t y = 0;
};

class TouchMixer {
public:
    TouchMixer(const PhysTouchInfo& phys, int uinputFd, bool swapAxes, bool flipX, bool flipY)
        : phys_(phys), ufd_(uinputFd), swapAxes_(swapAxes), flipX_(flipX), flipY_(flipY) {}

    void emitEvent(uint16_t type, uint16_t code, int32_t value) {
        input_event ev{};
        ev.type = type;
        ev.code = code;
        ev.value = value;
        ssize_t written = write(ufd_, &ev, sizeof(ev));
        (void)written;
    }

    void selectSlot(int slot) {
        if (currentUinputSlot_ != slot) {
            emitEvent(EV_ABS, ABS_MT_SLOT, slot);
            currentUinputSlot_ = slot;
        }
    }

    int32_t nextTrackingId() {
        int32_t id = trackingSeq_++;
        if (trackingSeq_ > 65000) trackingSeq_ = 1;
        return id;
    }

    int activeTouchCount() const {
        int count = 0;
        for (const auto& s : physSlots_) if (s.active) ++count;
        for (const auto& s : aiSlots_) if (s.active) ++count;
        return count;
    }

    void syncBtnTouch() {
        const bool shouldDown = activeTouchCount() > 0;
        if (shouldDown != btnTouchDown_) {
            emitEvent(EV_KEY, BTN_TOUCH, shouldDown ? 1 : 0);
            emitEvent(EV_KEY, BTN_TOOL_FINGER, shouldDown ? 1 : 0);
            btnTouchDown_ = shouldDown;
        }
    }

    void handlePhysicalEvent(const input_event& ev) {
        if (ev.type == EV_SYN && ev.code == SYN_DROPPED) {
            bool anyReleased = false;
            for (int i = 0; i < kPhysMaxSlots; ++i) {
                if (physSlots_[i].active) {
                    physSlots_[i].active = false;
                    physSlots_[i].rawTrackingId = -1;
                    physSlots_[i].trackingId = -1;
                    selectSlot(i);
                    emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
                    anyReleased = true;
                }
            }
            if (anyReleased) {
                syncBtnTouch();
                emitEvent(EV_SYN, SYN_REPORT, 0);
            }
            physFrameDirty_ = false;
            droppingUntilReport_ = true;
            return;
        }
        if (droppingUntilReport_) {
            if (ev.type == EV_ABS && ev.code == ABS_MT_SLOT) {
                // Keep local slot index aligned with kernel MT Type-B cursor without emitting.
                physCurrentSlot_ = ev.value;
            } else if (ev.type == EV_SYN && ev.code == SYN_REPORT) {
                droppingUntilReport_ = false;
                physFrameDirty_ = false;
            }
            return;
        }
        if (ev.type == EV_ABS) {
            if (ev.code == ABS_MT_SLOT) {
                physCurrentSlot_ = ev.value;
                return;
            }
            if (physCurrentSlot_ < 0 || physCurrentSlot_ >= kPhysMaxSlots) {
                return;
            }
            if (ev.code == ABS_MT_TRACKING_ID) {
                auto& ps = physSlots_[physCurrentSlot_];
                if (ev.value < 0) {
                    if (ps.active) {
                        ps.active = false;
                        ps.rawTrackingId = -1;
                        ps.trackingId = -1;
                        selectSlot(physCurrentSlot_);
                        emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
                        physFrameDirty_ = true;
                    }
                } else {
                    if (!ps.active || ps.rawTrackingId != ev.value) {
                        ps.active = true;
                        ps.rawTrackingId = ev.value;
                        ps.trackingId = nextTrackingId();
                        selectSlot(physCurrentSlot_);
                        emitEvent(EV_ABS, ABS_MT_TRACKING_ID, ps.trackingId);
                        physFrameDirty_ = true;
                    }
                }
                return;
            }
            // Never forward orphan coordinates/pressure for an inactive or SYN_DROPPED-released slot (Issue #8).
            if (!physSlots_[physCurrentSlot_].active) {
                return;
            }
            if (ev.code == ABS_MT_POSITION_X || ev.code == ABS_MT_POSITION_Y) {
                if (ev.code == ABS_MT_POSITION_X) physSlots_[physCurrentSlot_].x = ev.value;
                if (ev.code == ABS_MT_POSITION_Y) physSlots_[physCurrentSlot_].y = ev.value;
                selectSlot(physCurrentSlot_);
                emitEvent(EV_ABS, ev.code, ev.value);
                physFrameDirty_ = true;
                return;
            }
            if (ev.code == ABS_MT_TOUCH_MAJOR) {
                if (ev.value > 0) {
                    lastPhysMajor_ = std::clamp<int32_t>(ev.value, 1, std::max<int32_t>(16, phys_.major.max / 16));
                }
                if (phys_.hasMajor) {
                    selectSlot(physCurrentSlot_);
                    emitEvent(EV_ABS, ev.code, ev.value);
                    physFrameDirty_ = true;
                }
                return;
            }
            if (ev.code == ABS_MT_PRESSURE) {
                if (ev.value > 0) {
                    lastPhysPressure_ = std::clamp<int32_t>(ev.value, 1, std::max<int32_t>(64, phys_.pressure.max / 2));
                }
                if (phys_.hasPressure) {
                    selectSlot(physCurrentSlot_);
                    emitEvent(EV_ABS, ev.code, ev.value);
                    physFrameDirty_ = true;
                }
                return;
            }
            return;
        }

        if (ev.type == EV_KEY && (ev.code == BTN_TOUCH || ev.code == BTN_TOOL_FINGER)) {
            return;
        }

        if (ev.type == EV_SYN && ev.code == SYN_REPORT) {
            if (physFrameDirty_) {
                syncBtnTouch();
                emitEvent(EV_SYN, SYN_REPORT, 0);
                physFrameDirty_ = false;
            }
        }
    }

    bool mapNormalizedToPanel(float nx, float ny, int rotationDeg, int32_t& outX, int32_t& outY) const {
        if (!std::isfinite(nx) || !std::isfinite(ny)) return false;
        nx = std::clamp(nx, 0.0f, 1.0f);
        ny = std::clamp(ny, 0.0f, 1.0f);
        float px = nx;
        float py = ny;
        switch (rotationDeg) {
            case 90:
                px = 1.0f - ny;
                py = nx;
                break;
            case 180:
                px = 1.0f - nx;
                py = 1.0f - ny;
                break;
            case 270:
                px = ny;
                py = 1.0f - nx;
                break;
            default:
                break;
        }
        if (swapAxes_) std::swap(px, py);
        if (flipX_) px = 1.0f - px;
        if (flipY_) py = 1.0f - py;

        const double spanX = static_cast<double>(phys_.x.max) - static_cast<double>(phys_.x.min);
        const double spanY = static_cast<double>(phys_.y.max) - static_cast<double>(phys_.y.min);
        outX = static_cast<int32_t>(std::llround(static_cast<double>(phys_.x.min) + static_cast<double>(px) * spanX));
        outY = static_cast<int32_t>(std::llround(static_cast<double>(phys_.y.min) + static_cast<double>(py) * spanY));
        return true;
    }

    void aiDown(int aiSlot, float nx, float ny, int rotationDeg, int64_t releaseAtMs) {
        if (aiSlot < 0 || aiSlot >= kAiSlotCount) return;
        int32_t x = 0, y = 0;
        if (!mapNormalizedToPanel(nx, ny, rotationDeg, x, y)) return;

        auto& s = aiSlots_[aiSlot];
        const int uSlot = kAiSlotBase + aiSlot;
        selectSlot(uSlot);
        if (s.active) {
            s.active = false;
            emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
            syncBtnTouch();
            emitEvent(EV_SYN, SYN_REPORT, 0);
            selectSlot(uSlot);
        }
        s.active = true;
        s.trackingId = nextTrackingId();
        s.x = x;
        s.y = y;
        s.tapReleaseAtMs = releaseAtMs;

        emitEvent(EV_ABS, ABS_MT_TRACKING_ID, s.trackingId);
        emitEvent(EV_ABS, ABS_MT_POSITION_X, x);
        emitEvent(EV_ABS, ABS_MT_POSITION_Y, y);
        if (phys_.hasMajor) {
            const int32_t aiMajor = lastPhysMajor_ > 0
                ? lastPhysMajor_
                : std::clamp<int32_t>(phys_.major.max / 32, 1, 12);
            emitEvent(EV_ABS, ABS_MT_TOUCH_MAJOR, aiMajor);
        }
        if (phys_.hasPressure) {
            const int32_t aiPressure = lastPhysPressure_ > 0
                ? lastPhysPressure_
                : std::clamp<int32_t>(phys_.pressure.max / 4, 1, 64);
            emitEvent(EV_ABS, ABS_MT_PRESSURE, aiPressure);
        }
        syncBtnTouch();
        emitEvent(EV_SYN, SYN_REPORT, 0);
    }

    void aiMove(int aiSlot, float nx, float ny, int rotationDeg) {
        if (aiSlot < 0 || aiSlot >= kAiSlotCount) return;
        auto& s = aiSlots_[aiSlot];
        if (!s.active) return;
        int32_t x = 0, y = 0;
        if (!mapNormalizedToPanel(nx, ny, rotationDeg, x, y)) return;
        s.x = x;
        s.y = y;
        selectSlot(kAiSlotBase + aiSlot);
        emitEvent(EV_ABS, ABS_MT_POSITION_X, x);
        emitEvent(EV_ABS, ABS_MT_POSITION_Y, y);
        emitEvent(EV_SYN, SYN_REPORT, 0);
    }

    void aiUp(int aiSlot) {
        if (aiSlot < 0 || aiSlot >= kAiSlotCount) return;
        auto& s = aiSlots_[aiSlot];
        if (!s.active) return;
        s.active = false;
        s.trackingId = -1;
        s.tapReleaseAtMs = 0;

        selectSlot(kAiSlotBase + aiSlot);
        emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
        syncBtnTouch();
        emitEvent(EV_SYN, SYN_REPORT, 0);
    }

    void releaseAllAi() {
        bool any = false;
        for (int i = 0; i < kAiSlotCount; ++i) {
            if (!aiSlots_[i].active) continue;
            aiSlots_[i].active = false;
            aiSlots_[i].trackingId = -1;
            aiSlots_[i].tapReleaseAtMs = 0;
            selectSlot(kAiSlotBase + i);
            emitEvent(EV_ABS, ABS_MT_TRACKING_ID, -1);
            any = true;
        }
        if (any) {
            syncBtnTouch();
            emitEvent(EV_SYN, SYN_REPORT, 0);
        }
    }

    int nextTimeoutMs(int64_t now) const {
        int64_t earliest = -1;
        for (const auto& s : aiSlots_) {
            if (s.active && s.tapReleaseAtMs > 0) {
                if (earliest < 0 || s.tapReleaseAtMs < earliest) {
                    earliest = s.tapReleaseAtMs;
                }
            }
        }
        if (earliest < 0) return -1;
        const int64_t diff = earliest - now;
        return diff <= 0 ? 0 : static_cast<int>(std::min<int64_t>(diff, 60000));
    }

    void processExpiredTaps(int64_t now) {
        for (int i = 0; i < kAiSlotCount; ++i) {
            if (aiSlots_[i].active && aiSlots_[i].tapReleaseAtMs > 0 && now >= aiSlots_[i].tapReleaseAtMs) {
                aiUp(i);
            }
        }
    }

private:
    const PhysTouchInfo& phys_;
    int ufd_;
    bool swapAxes_;
    bool flipX_;
    bool flipY_;

    std::array<PhysSlotState, kPhysMaxSlots> physSlots_{};
    std::array<AiSlotState, kAiSlotCount> aiSlots_{};
    int physCurrentSlot_ = 0;
    int currentUinputSlot_ = -1;
    int32_t trackingSeq_ = 100;
    int32_t lastPhysMajor_ = 0;
    int32_t lastPhysPressure_ = 0;
    bool btnTouchDown_ = false;
    bool physFrameDirty_ = false;
    bool droppingUntilReport_ = false;
};

} // namespace

int main(int argc, char** argv) {
    std::string explicitDevice;
    bool swapAxes = false;
    bool flipX = false;
    bool flipY = false;

    for (int i = 1; i < argc; ++i) {
        if (std::strcmp(argv[i], "--device") == 0 && i + 1 < argc) {
            explicitDevice = argv[++i];
        } else if (std::strcmp(argv[i], "--swap-axes") == 0) {
            swapAxes = true;
        } else if (std::strcmp(argv[i], "--flip-x") == 0) {
            flipX = true;
        } else if (std::strcmp(argv[i], "--flip-y") == 0) {
            flipY = true;
        }
    }

    std::signal(SIGINT, handleSignal);
    std::signal(SIGTERM, handleSignal);
    std::signal(SIGHUP, handleSignal);
    std::signal(SIGPIPE, SIG_IGN);

    PhysTouchInfo phys;
    if (!findPhysicalTouchscreen(explicitDevice, phys)) {
        std::fprintf(stderr, "{\"status\":\"error\",\"message\":\"no physical touchscreen found\"}\n");
        std::fflush(stderr);
        return 1;
    }

    int ufd = createUinputTouchDevice(phys);
    if (ufd < 0) {
        std::fprintf(stderr, "{\"status\":\"error\",\"message\":\"failed to create uinput device: %s\"}\n", std::strerror(errno));
        std::fflush(stderr);
        close(phys.fd);
        return 2;
    }

    // Set STDIN non-blocking so epoll drains command pipe cleanly without stalls.
    const int stdinFlags = fcntl(STDIN_FILENO, F_GETFL, 0);
    if (stdinFlags >= 0) {
        fcntl(STDIN_FILENO, F_SETFL, stdinFlags | O_NONBLOCK);
    }

    // Set up the input and parent-death watches before taking exclusive input.
    int epfd = epoll_create1(EPOLL_CLOEXEC);
    auto addEpoll = [epfd](int fd, uint32_t events) {
        if (epfd < 0) return false;
        epoll_event ev{};
        ev.events = events;
        ev.data.fd = fd;
        return epoll_ctl(epfd, EPOLL_CTL_ADD, fd, &ev) == 0;
    };
    int physClk = CLOCK_MONOTONIC;
    ioctl(phys.fd, EVIOCSCLOCKID, &physClk);
    std::vector<int> volFds = openVolumeKeyDevices(phys.path);
    std::unordered_map<int, EmergencyStopKey> stopKeys;
    bool volumeWatch = false;
    for (int fd : volFds) {
        if (addEpoll(fd, EPOLLIN)) {
            stopKeys.emplace(fd, EmergencyStopKey{});
            volumeWatch = true;
        }
    }
    auto cleanupFds = [&](bool ungrab) {
        if (epfd >= 0) close(epfd);
        for (int vfd : volFds) {
            if (vfd >= 0) close(vfd);
        }
        volFds.clear();
        if (ungrab) ioctl(phys.fd, EVIOCGRAB, 0);
        close(phys.fd);
        ioctl(ufd, UI_DEV_DESTROY);
        close(ufd);
    };
    if (epfd < 0 || !addEpoll(phys.fd, EPOLLIN) ||
        !addEpoll(STDIN_FILENO, EPOLLIN | EPOLLHUP | EPOLLERR | EPOLLRDHUP) || !volumeWatch) {
        std::fprintf(stderr, "{\"status\":\"error\",\"message\":\"input or emergency-stop monitoring unavailable\"}\n");
        std::fflush(stderr);
        cleanupFds(false);
        return 3;
    }

    // Wait briefly so Android InputManager registers the virtual touchscreen before grabbing physical.
    usleep(150000);
    if (ioctl(phys.fd, EVIOCGRAB, 1) < 0) {
        std::fprintf(stderr, "{\"status\":\"error\",\"message\":\"EVIOCGRAB failed: %s\"}\n", std::strerror(errno));
        std::fflush(stderr);
        cleanupFds(false);
        return 4;
    }

    std::printf(
        "{\"status\":\"ready\",\"phys\":\"%s\",\"name\":\"%s\",\"minX\":%d,\"maxX\":%d,\"minY\":%d,\"maxY\":%d}\n",
        phys.path.c_str(), phys.name.c_str(), phys.x.min, phys.x.max, phys.y.min, phys.y.max
    );
    std::fflush(stdout);

    TouchMixer mixer(phys, ufd, swapAxes, flipX, flipY);
    std::string cmdBuffer;
    stopKeys.emplace(phys.fd, EmergencyStopKey{});
    bool running = true;
    bool emergencyStop = false;
    auto checkEmergencyKey = [&](int sourceFd, const input_event& ev) {
        if (stopKeys[sourceFd].observe(ev)) {
            emergencyStop = true;
            running = false;
        }
    };

    std::array<epoll_event, 16> events{};
    while (running && !g_signal_stop) {
        const int timeout = mixer.nextTimeoutMs(nowMs());
        const int nfds = epoll_wait(epfd, events.data(), static_cast<int>(events.size()), timeout);
        if (nfds < 0) {
            if (errno == EINTR) continue;
            break;
        }

        const int64_t currentMs = nowMs();
        mixer.processExpiredTaps(currentMs);

        for (int i = 0; i < nfds && running; ++i) {
            const int fd = events[i].data.fd;
            const uint32_t mask = events[i].events;

            if (mask & (EPOLLHUP | EPOLLERR | EPOLLRDHUP)) {
                if (fd == STDIN_FILENO || fd == phys.fd) {
                    running = false;
                    break;
                }
                // Hot-unplugged auxiliary volume-key peripheral (e.g. Bluetooth headset): detach safely (H-P7).
                epoll_ctl(epfd, EPOLL_CTL_DEL, fd, nullptr);
                stopKeys.erase(fd);
                for (int& vfd : volFds) {
                    if (vfd == fd) {
                        close(vfd);
                        vfd = -1;
                    }
                }
                continue;
            }
            if (fd == STDIN_FILENO) {
                if (mask & EPOLLIN) {
                    char rx[1024];
                    while (true) {
                        const ssize_t n = read(STDIN_FILENO, rx, sizeof(rx));
                        if (n == 0) {
                            running = false;
                            break;
                        }
                        if (n < 0) {
                            if (errno != EAGAIN && errno != EWOULDBLOCK) {
                                running = false;
                            }
                            break;
                        }
                        if (cmdBuffer.size() + static_cast<size_t>(n) > 65536) {
                            cmdBuffer.clear();
                        }
                        cmdBuffer.append(rx, static_cast<size_t>(n));
                        size_t nl = std::string::npos;
                        while ((nl = cmdBuffer.find('\n')) != std::string::npos) {
                            std::string line = cmdBuffer.substr(0, nl);
                            cmdBuffer.erase(0, nl + 1);
                            if (!line.empty() && line.back() == '\r') line.pop_back();
                            if (line.empty()) continue;

                            int slot = 0, rot = 0, dur = 40;
                            float nx = 0.0f, ny = 0.0f;
                            if (std::sscanf(line.c_str(), "TAP %d %f %f %d %d", &slot, &nx, &ny, &dur, &rot) == 5) {
                                dur = std::clamp(dur, 10, 5000);
                                mixer.aiDown(slot, nx, ny, rot, nowMs() + dur);
                            } else if (std::sscanf(line.c_str(), "DOWN %d %f %f %d", &slot, &nx, &ny, &rot) == 4) {
                                mixer.aiDown(slot, nx, ny, rot, 0);
                            } else if (std::sscanf(line.c_str(), "MOVE %d %f %f %d", &slot, &nx, &ny, &rot) == 4) {
                                mixer.aiMove(slot, nx, ny, rot);
                            } else if (std::sscanf(line.c_str(), "UP %d", &slot) == 1) {
                                mixer.aiUp(slot);
                            } else if (line == "RELEASE_ALL") {
                                mixer.releaseAllAi();
                            } else if (line == "PING") {
                                std::printf("PONG\n");
                                std::fflush(stdout);
                            } else if (line == "QUIT") {
                                running = false;
                                break;
                            }
                        }
                    }
                }
            } else if (fd == phys.fd) {
                input_event buf[64];
                while (running) {
                    const ssize_t n = read(phys.fd, buf, sizeof(buf));
                    if (n <= 0) break;
                    const size_t cnt = static_cast<size_t>(n) / sizeof(input_event);
                    for (size_t k = 0; k < cnt && running; ++k) {
                        checkEmergencyKey(phys.fd, buf[k]);
                        mixer.handlePhysicalEvent(buf[k]);
                    }
                }
            } else {
                // Emergency kill switch: 3 rapid Volume-Down presses within 1.5s.
                input_event kbuf[16];
                while (running) {
                    const ssize_t n = read(fd, kbuf, sizeof(kbuf));
                    if (n <= 0) break;
                    const size_t cnt = static_cast<size_t>(n) / sizeof(input_event);
                    for (size_t k = 0; k < cnt && running; ++k) {
                        checkEmergencyKey(fd, kbuf[k]);
                    }
                }
            }
        }
    }

    mixer.releaseAllAi();
    cleanupFds(true);
    if (emergencyStop) {
        std::puts("{\"status\":\"emergency_stop\"}");
        std::fflush(stdout);
    }
    return 0;
}
