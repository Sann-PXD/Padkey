package com.example.padkey;

interface IKeyService {
    void destroy() = 16777114;
    void key(int action, int code, int meta, int source) = 1;
    void touch(int action, int key, float x, float y) = 2;
}
