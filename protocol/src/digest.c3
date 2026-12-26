module lmp;

import std::hash::sha256;

// Element identity used by VERDICT: the SHA-256 of the exact element bytes.
const int DIGEST_SIZE = sha256::HASH_SIZE;

fn char[DIGEST_SIZE] element_digest(char[] data) => sha256::hash(data);