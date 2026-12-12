#include "OtaVerdict.h"

OtaVerdict::Act OtaVerdict::tick(uint32_t nowMs, bool started)
{
    if (!_trial || _done) return Act::None;
    if (started) {
        _done = true;
        return Act::Confirm;
    }
    if (nowMs > START_MS) {
        _done = true;
        return Act::Revert;
    }
    return Act::None;
}
