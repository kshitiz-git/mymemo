// Host test for prefix_cache.h. No llama.cpp, no Android: made-up token ids only.
//   g++ -std=c++17 -Wall -Wextra -I llama-runtime/src/main/cpp llama-runtime/host-test/prefix_cache_test.cpp -o prefix_cache_test && ./prefix_cache_test
#include <cstdio>
#include <cstdlib>

#include "prefix_cache.h"

using prefix_cache::Tokens;

static int failures = 0;

#define CHECK(condition)                                                                  \
    do {                                                                                  \
        if (!(condition)) {                                                               \
            std::printf("FAIL line %d: %s\n", __LINE__, #condition);                      \
            ++failures;                                                                   \
        }                                                                                 \
    } while (0)

int main() {
    const Tokens system = {2, 10, 11, 12, 13};  // the shared start of two prompts

    // commonLength
    CHECK(prefix_cache::commonLength({}, {}) == 0);
    CHECK(prefix_cache::commonLength({1, 2, 3}, {}) == 0);
    CHECK(prefix_cache::commonLength({1, 2, 3}, {1, 2, 3}) == 3);
    CHECK(prefix_cache::commonLength({1, 2, 3}, {1, 2, 9, 3}) == 2);
    CHECK(prefix_cache::commonLength({1, 2, 3}, {1, 2, 3, 4, 5}) == 3);  // cache is a prefix of the prompt
    CHECK(prefix_cache::commonLength({9, 2, 3}, {1, 2, 3}) == 0);        // later equal tokens do not count

    // keepLength: a next question shares only the system start; the rest is evicted
    Tokens cached = system;
    cached.insert(cached.end(), {20, 21, 22, 23});  // passages of the last question
    cached.insert(cached.end(), {30, 31});          // its generated reply
    Tokens next = system;
    next.insert(next.end(), {40, 41, 42, 43, 44});  // different passages
    CHECK(prefix_cache::keepLength(cached, next) == system.size());

    // an identical prompt still re-decodes its last token, because that is where the logits come from
    CHECK(prefix_cache::keepLength(system, system) == system.size() - 1);
    // a prompt that is a strict prefix of the cache (cache also holds a reply) is capped the same way
    CHECK(prefix_cache::keepLength(cached, system) == system.size() - 1);
    // the cache is a strict prefix of the prompt: all of it stays
    CHECK(prefix_cache::keepLength(system, next) == system.size());

    // nothing shared, empty cache, empty or one-token prompt: start from an empty cache
    CHECK(prefix_cache::keepLength({7, 8}, system) == 0);
    CHECK(prefix_cache::keepLength({}, system) == 0);
    CHECK(prefix_cache::keepLength(system, {}) == 0);
    CHECK(prefix_cache::keepLength({2}, {2}) == 0);

    // a reply token that is not in the new prompt is never kept
    const Tokens afterReply = {1, 2, 3, 50};  // 50 was generated
    CHECK(prefix_cache::keepLength(afterReply, {1, 2, 3, 60, 61}) == 3);
    // ...but one that really is in it (the reply was re-sent as history) is
    CHECK(prefix_cache::keepLength(afterReply, {1, 2, 3, 50, 61}) == 4);

    // cacheMatches, full-size cache (window 0): positions 0..size-1 must all be there
    CHECK(prefix_cache::cacheMatches(0, 10, 11, 5, 0));
    CHECK(!prefix_cache::cacheMatches(-1, -1, 0, 5, 0));   // empty cache
    CHECK(!prefix_cache::cacheMatches(0, 9, 11, 5, 0));    // cache holds less than the mirror says
    CHECK(!prefix_cache::cacheMatches(0, 11, 11, 5, 0));   // cache holds more than the mirror says
    // sliding window 512: positions before keep-512 may be gone, nearer ones may not
    CHECK(prefix_cache::cacheMatches(0, 899, 900, 800, 512));
    CHECK(prefix_cache::cacheMatches(288, 899, 900, 800, 512));   // 288 == 800 - 512
    CHECK(!prefix_cache::cacheMatches(289, 899, 900, 800, 512));  // one position too late
    CHECK(!prefix_cache::cacheMatches(300, 899, 900, 100, 512));  // keep inside the window, origin lost
    CHECK(prefix_cache::cacheMatches(0, 899, 900, 100, 512));
    CHECK(prefix_cache::cacheMatches(0, 899, 900, 100, -1));      // a model reporting no window

    if (failures == 0) std::printf("prefix_cache_test: all checks passed\n");
    return failures == 0 ? EXIT_SUCCESS : EXIT_FAILURE;
}
