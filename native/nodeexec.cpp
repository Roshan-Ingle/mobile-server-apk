#include <dlfcn.h>
#include <cstdio>
#include <cstdlib>

typedef int (*NodeStartFn)(int, char**);

int main(int argc, char** argv) {
    void* handle = dlopen("libnode.so", RTLD_NOW | RTLD_GLOBAL);
    if (!handle) {
        fprintf(stderr, "Failed to load libnode.so: %s\n", dlerror());
        return 1;
    }
    NodeStartFn startFn = reinterpret_cast<NodeStartFn>(dlsym(handle, "_ZN4node5StartEiPPc"));
    if (!startFn) {
        fprintf(stderr, "Failed to find node::Start symbol: %s\n", dlerror());
        return 1;
    }
    return startFn(argc, argv);
}
