#include <dlfcn.h>
#include <libgen.h>
#include <limits.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

typedef int (*NodeStartFn)(int, char**);

int main(int argc, char** argv) {
    char exePath[PATH_MAX] = {0};
    ssize_t len = readlink("/proc/self/exe", exePath, sizeof(exePath) - 1);
    std::string dir;
    if (len > 0) {
        exePath[len] = '\0';
        char* d = dirname(exePath);
        if (d) dir = std::string(d) + "/";
    }

    // Preload libc++_shared.so explicitly from the same nativeLibraryDir
    std::string cppPath = dir + "libc++_shared.so";
    dlopen(cppPath.c_str(), RTLD_NOW | RTLD_GLOBAL);

    std::string nodePath = dir + "libnode.so";
    void* handle = dlopen(nodePath.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!handle) {
        handle = dlopen("libnode.so", RTLD_NOW | RTLD_GLOBAL);
    }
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
