#include <unity.h>
#include <string.h>
#include "link/UsbPage.h"

// The WebUSB landing page (src/link/UsbPage.h, #449): only a github.com
// address, and the descriptor a host reads for it.

void setUp() { UsbPage::set(""); }
void tearDown() {}

void test_only_a_github_address()
{
    TEST_ASSERT_TRUE(UsbPage::valid(""));
    TEST_ASSERT_TRUE(UsbPage::valid("https://github.com/o/megaopen-logs/blob/HEAD/mo-4580/LATEST.md"));
    TEST_ASSERT_FALSE(UsbPage::valid(nullptr));
    TEST_ASSERT_FALSE(UsbPage::valid("https://github.com/"));                 // nothing after the host
    TEST_ASSERT_FALSE(UsbPage::valid("http://github.com/o/r"));
    TEST_ASSERT_FALSE(UsbPage::valid("https://github.com.evil.example/x"));
    TEST_ASSERT_TRUE(UsbPage::valid("https://github.com/o/r"));
    TEST_ASSERT_FALSE(UsbPage::valid("https://github.com/o r"));
    TEST_ASSERT_FALSE(UsbPage::valid("https://github.com/o/\"r"));
    TEST_ASSERT_FALSE(UsbPage::valid("https://github.com/o/r?token=\x7f"));
    char big[UsbPage::MAX + 2];
    memset(big, 'a', sizeof(big) - 1);
    memcpy(big, "https://github.com/", 19);
    big[sizeof(big) - 1] = 0;                                                // MAX + 1
    TEST_ASSERT_FALSE(UsbPage::valid(big));
    big[UsbPage::MAX] = 0;
    TEST_ASSERT_TRUE(UsbPage::valid(big));
}

void test_the_descriptor()
{
    uint8_t d[3 + UsbPage::MAX];
    TEST_ASSERT_EQUAL(0, UsbPage::descriptor(d, sizeof(d)));                 // none: the core answers
    const char* u = "https://github.com/o/r/blob/HEAD/mo-4580/LATEST.md";
    UsbPage::set(u);
    const size_t n = UsbPage::descriptor(d, sizeof(d));
    TEST_ASSERT_EQUAL(3 + strlen(u), n);
    TEST_ASSERT_EQUAL_UINT8(n, d[0]);
    TEST_ASSERT_EQUAL_UINT8(3, d[1]);                                        // WEBUSB_URL
    TEST_ASSERT_EQUAL_UINT8(255, d[2]);                                      // the scheme is in the text
    TEST_ASSERT_EQUAL_MEMORY(u, d + 3, strlen(u));
    TEST_ASSERT_EQUAL(0, UsbPage::descriptor(d, 10));                        // no room: none
    UsbPage::set("https://evil.example/");                                   // not valid: the build's page
    TEST_ASSERT_EQUAL(0, UsbPage::descriptor(d, sizeof(d)));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_only_a_github_address);
    RUN_TEST(test_the_descriptor);
    return UNITY_END();
}
