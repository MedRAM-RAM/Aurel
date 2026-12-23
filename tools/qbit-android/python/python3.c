// The python3 program qBittorrent runs its search plugins with. The official Python for Android is only a library
// (meant to be embedded in an app), so this is the missing executable: everything else is in libpython3.14.so.
#include <Python.h>
#include <signal.h>
#include <sys/prctl.h>
#include <unistd.h>

// qBittorrent starts one process per search plugin, up to os.cpu_count() of them, about 20 MB each. Phones have many
// cores but not always the memory for it, so the count is also held to one per GB of RAM (and never below two).
static int plugin_processes(void) {
    long cores = sysconf(_SC_NPROCESSORS_ONLN);
    long gb = (long)(((long long)sysconf(_SC_PHYS_PAGES) * sysconf(_SC_PAGE_SIZE) + (1LL << 29)) >> 30);
    if (gb < 2) gb = 2;
    return (int)(cores < 1 ? 1 : cores < gb ? cores : gb);
}

int main(int argc, char **argv) {
    // Stopping a search kills only the process that qBittorrent started: the plugin processes under it end with it.
    prctl(PR_SET_PDEATHSIG, SIGTERM);
    PyConfig config;
    PyConfig_InitPythonConfig(&config);
    config.cpu_count = plugin_processes();
    PyStatus status = PyConfig_SetBytesArgv(&config, argc, argv);
    if (!PyStatus_Exception(status)) status = Py_InitializeFromConfig(&config);
    PyConfig_Clear(&config);
    if (PyStatus_Exception(status)) Py_ExitStatusException(status);
    return Py_RunMain();
}
