// Which source reaches the glass.
//
// Its failures are not crashes — they are a panel that shows the wrong thing,
// or nothing, while every counter reads healthy. Two behaviours are pinned:
//
//   * what `auto` picks, and WHEN it changes its mind: the app on the head
//     unit while it plays, else the head unit's own text.
//   * what happens when a slot was never registered: a quiet "nothing to
//     show" rather than a null dereference.
#include <unity.h>
#include <string.h>

#include "media/MediaRouter.h"

void setUp() {}
void tearDown() {}

// A source that is whatever the test needs it to be.
class FakeSource : public IMediaSource {
public:
    FakeSource(const char* n, bool live) : _name(n), _live(live) {}

    const MediaInfo& current() const override { return _info; }
    bool active() const override { return _live; }
    const char* statusText() const override { return _status; }
    const char* name() const override { return _name; }

    void setLive(bool v) { _live = v; }
    void setTitle(const char* t) { _info.title = t; }
    void setStatus(const char* s) { _status = s; }

    // Proves snapshot() is forwarded rather than reimplemented: the router must
    // hand back what the SOURCE decided to publish, not a copy of current().
    MediaInfo snapshot() const override {
        MediaInfo m = _info;
        m.title += "|snap";
        return m;
    }

    // The bounded read the panel task uses; `busy` plays a held mutex.
    bool trySnapshot(MediaInfo& out, uint32_t) const override {
        if (_busy) return false;
        out = snapshot();
        return true;
    }
    void setBusy(bool b) { _busy = b; }

private:
    MediaInfo _info;
    const char* _name;
    bool _live;
    const char* _status = "";
    bool _busy = false;
};

// ---- the mode string, which is what NVS and the settings store -------------

static void test_mode_strings_round_trip()
{
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu,   MediaRouter::modeFromStr("hu"));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Auto, MediaRouter::modeFromStr("auto"));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::App,  MediaRouter::modeFromStr("app"));
    TEST_ASSERT_EQUAL_STRING("hu",   MediaRouter::modeStr(MediaRouter::Mode::Hu));
    TEST_ASSERT_EQUAL_STRING("auto", MediaRouter::modeStr(MediaRouter::Mode::Auto));
    TEST_ASSERT_EQUAL_STRING("app",  MediaRouter::modeStr(MediaRouter::Mode::App));
}

// Junk, and the iPhone's old "ams" (no Bluetooth since 2.0), land on the head unit.
static void test_junk_and_null_fall_back_to_the_head_unit()
{
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu, MediaRouter::modeFromStr("ams"));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu, MediaRouter::modeFromStr("nonsense"));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu, MediaRouter::modeFromStr(""));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu, MediaRouter::modeFromStr(nullptr));
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Hu, MediaRouter().mode());
}

// The pickable rows are the settings' list: no "ams".
static void test_the_sources_offered()
{
    uint8_t picks = 0;
    for (const auto& r : MediaRouter::SOURCES) {
        TEST_ASSERT_TRUE(strcmp(r.id, "ams") != 0);
        if (r.pick) ++picks;
    }
    TEST_ASSERT_EQUAL(3, picks);
}

// ---- explicit modes --------------------------------------------------------

static void test_explicit_modes_pick_their_own_source_even_when_dead()
{
    FakeSource app("app", false), hu("hu", true);
    MediaRouter r;
    r.setHu(&hu);
    r.setApp(&app);

    // The app with nothing playing still renders ITS status line: silently
    // showing the head unit instead would be a screen that lies about where
    // it came from.
    r.setMode(MediaRouter::Mode::App);
    TEST_ASSERT_EQUAL_PTR(&app, r.activeSource());
    TEST_ASSERT_FALSE(r.active());
    TEST_ASSERT_EQUAL_STRING("app", r.sourceName());

    r.setMode(MediaRouter::Mode::Hu);
    TEST_ASSERT_EQUAL_PTR(&hu, r.activeSource());
    TEST_ASSERT_TRUE(r.active());
    TEST_ASSERT_EQUAL_STRING("hu", r.sourceName());
}

// ---- auto ------------------------------------------------------------------

static void test_auto_prefers_the_app_while_it_plays_then_the_head_unit()
{
    FakeSource app("app", true), hu("hu", true);
    MediaRouter r;
    r.setHu(&hu);
    r.setApp(&app);
    r.setMode(MediaRouter::Mode::Auto);
    TEST_ASSERT_EQUAL_PTR(&app, r.activeSource());

    // Re-evaluated per call, not latched: the glass follows what plays.
    app.setLive(false);
    TEST_ASSERT_EQUAL_PTR(&hu, r.activeSource());
    hu.setLive(false);
    TEST_ASSERT_EQUAL_PTR(&hu, r.activeSource());    // a quiet head unit still owns the glass
    app.setLive(true);
    TEST_ASSERT_EQUAL_PTR(&app, r.activeSource());
}

static void test_auto_with_no_head_unit_registered_is_just_the_app()
{
    FakeSource app("app", false);
    MediaRouter r;
    r.setApp(&app);
    r.setMode(MediaRouter::Mode::Auto);
    TEST_ASSERT_EQUAL_PTR(&app, r.activeSource());
}

// ---- unregistered slots ----------------------------------------------------

static void test_a_null_slot_is_answered_and_not_dereferenced()
{
    MediaRouter r;
    r.setMode(MediaRouter::Mode::Hu);

    TEST_ASSERT_NULL(r.activeSource());
    TEST_ASSERT_FALSE(r.active());
    TEST_ASSERT_EQUAL_STRING("none", r.sourceName());
    TEST_ASSERT_EQUAL_STRING("no media source", r.statusText());
    // An empty MediaInfo, not a wild reference.
    TEST_ASSERT_TRUE(r.current().title.empty());
    TEST_ASSERT_TRUE(r.snapshot().title.empty());
}

static void test_selecting_the_missing_half_of_a_pair_is_still_safe()
{
    FakeSource hu("hu", true);
    MediaRouter r;
    r.setHu(&hu);
    r.setMode(MediaRouter::Mode::App);         // the slot that was never filled
    TEST_ASSERT_NULL(r.activeSource());
    TEST_ASSERT_FALSE(r.active());
    TEST_ASSERT_TRUE(r.current().title.empty());
}

// ---- forwarding ------------------------------------------------------------

static void test_the_router_forwards_rather_than_reimplements()
{
    FakeSource app("app", true), hu("hu", true);
    app.setTitle("App Track");
    app.setStatus("app ok");
    hu.setTitle("HU Track");
    MediaRouter r;
    r.setHu(&hu);
    r.setApp(&app);
    r.setMode(MediaRouter::Mode::App);

    TEST_ASSERT_EQUAL_STRING("App Track", r.current().title.c_str());
    TEST_ASSERT_EQUAL_STRING("app ok", r.statusText());
    // snapshot() must go through the SOURCE's override: a source written from
    // another task returns a locked copy, and a router that returned current()
    // instead would hand a consumer the very race the interface prevents.
    TEST_ASSERT_EQUAL_STRING("App Track|snap", r.snapshot().title.c_str());

    r.setMode(MediaRouter::Mode::Hu);
    TEST_ASSERT_EQUAL_STRING("HU Track", r.current().title.c_str());
    TEST_ASSERT_EQUAL_STRING("HU Track|snap", r.snapshot().title.c_str());
}

// The panel task's read goes through the source's own bounded copy too, and a
// busy source is reported as such, not papered over with current().
static void test_try_snapshot_is_forwarded_and_can_say_busy()
{
    FakeSource hu("hu", true);
    hu.setTitle("HU Track");
    MediaRouter r;
    r.setHu(&hu);
    r.setMode(MediaRouter::Mode::Hu);

    MediaInfo m;
    TEST_ASSERT_TRUE(r.trySnapshot(m, 5));
    TEST_ASSERT_EQUAL_STRING("HU Track|snap", m.title.c_str());

    hu.setBusy(true);
    m.title = "kept";
    TEST_ASSERT_FALSE(r.trySnapshot(m, 5));
    TEST_ASSERT_EQUAL_STRING("kept", m.title.c_str());

    // No source in the slot: an empty answer, not a failure to retry for ever.
    r.setMode(MediaRouter::Mode::App);
    TEST_ASSERT_TRUE(r.trySnapshot(m, 5));
    TEST_ASSERT_TRUE(m.title.empty());
}

static void test_the_mode_is_readable_back()
{
    MediaRouter r;
    r.setMode(MediaRouter::Mode::Auto);
    TEST_ASSERT_EQUAL(MediaRouter::Mode::Auto, r.mode());
    TEST_ASSERT_EQUAL_STRING("auto", MediaRouter::modeStr(r.mode()));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_mode_strings_round_trip);
    RUN_TEST(test_junk_and_null_fall_back_to_the_head_unit);
    RUN_TEST(test_the_sources_offered);
    RUN_TEST(test_explicit_modes_pick_their_own_source_even_when_dead);
    RUN_TEST(test_auto_prefers_the_app_while_it_plays_then_the_head_unit);
    RUN_TEST(test_auto_with_no_head_unit_registered_is_just_the_app);
    RUN_TEST(test_a_null_slot_is_answered_and_not_dereferenced);
    RUN_TEST(test_selecting_the_missing_half_of_a_pair_is_still_safe);
    RUN_TEST(test_the_router_forwards_rather_than_reimplements);
    RUN_TEST(test_try_snapshot_is_forwarded_and_can_say_busy);
    RUN_TEST(test_the_mode_is_readable_back);
    return UNITY_END();
}
