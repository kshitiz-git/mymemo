// The decisions behind KV-cache prefix reuse, written without llama.cpp types so a host compiler can
// test them: llama-runtime/host-test/prefix_cache_test.cpp. m0_llama_jni.cpp applies the result to
// the real cache; nothing here touches it.
#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

namespace prefix_cache {

using Tokens = std::vector<int32_t>;  // llama_tokens is the same type

// How many leading tokens `a` and `b` have in common.
inline size_t commonLength(const Tokens &a, const Tokens &b) {
    const size_t limit = std::min(a.size(), b.size());
    size_t common = 0;
    while (common < limit && a[common] == b[common]) ++common;
    return common;
}

// How many of the cached tokens may stay for `prompt`; the rest of the cache is evicted. Never the
// whole prompt: only a decode produces the logits the first answer token is sampled from, so the
// last prompt token is always decoded again. 0 means "start from an empty cache".
inline size_t keepLength(const Tokens &cached, const Tokens &prompt) {
    if (prompt.empty()) return 0;
    return std::min(commonLength(cached, prompt), prompt.size() - 1);
}

// True when a cache that holds positions posMin..posMax of the sequence is exactly the cached
// tokens and can resume at `keep`. A cache that dropped old positions (posMin > 0, only a
// sliding-window cache does) is usable when the tokens it lost lie further back than the window
// that the next token attends to; otherwise the only correct move is to read the prompt again.
// An empty cache reports -1 for both and is never usable.
inline bool cacheMatches(int posMin, int posMax, size_t cachedSize, size_t keep, int slidingWindow) {
    const int window = std::max(0, slidingWindow);
    const int oldestNeeded = std::max(0, static_cast<int>(keep) - window);
    return posMin >= 0 && posMin <= oldestNeeded && posMax == static_cast<int>(cachedSize) - 1;
}

}  // namespace prefix_cache
