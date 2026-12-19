// Datasheet native launcher for Linux.

#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <libgen.h>
#include <limits.h>
#include <string>
#include <unistd.h>
#include <vector>

static std::string toLowerCopy(const std::string &s) {
    std::string out(s);
    for (char &c : out) {
        c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
    }
    return out;
}

static bool envEqualsIgnoreCase(const char *name, const char *expected) {
    const char *val = std::getenv(name);
    if (val == nullptr) {
        return false;
    }
    return toLowerCopy(val) == expected;
}

static bool shouldSuppressSplash(int argc, char **argv) {
    if (envEqualsIgnoreCase("DATASHEET_OPEN_BROWSER", "false")
            || envEqualsIgnoreCase("DATASHEET_MCP_STDIO", "true")
            || envEqualsIgnoreCase("DATASHEET_SPLASH", "false")) {
        return true;
    }
    for (int i = 1; i < argc; i++) {
        std::string arg = toLowerCopy(argv[i]);
        if (arg == "--noopen" || arg == "--no-open"
                || arg == "--no-splash" || arg == "--nosplash"
                || arg == "--mcp-stdio"
                || arg == "--version" || arg == "-v"
                || arg == "--help" || arg == "-h" || arg == "-?") {
            return true;
        }
    }
    return false;
}

static bool parseCommandLine(const std::string &cmdLine, std::vector<std::string> &tokens, std::string &error) {
    tokens.clear();
    error.clear();
    std::string current;
    bool inToken = false;
    bool inSingle = false;
    bool inDouble = false;

    for (size_t i = 0; i < cmdLine.size(); i++) {
        char c = cmdLine[i];
        if (!inSingle && !inDouble && (c == ' ' || c == '\t' || c == '\r' || c == '\n')) {
            if (inToken) {
                tokens.push_back(current);
                current.clear();
                inToken = false;
            }
            continue;
        }
        if (inDouble && c == '\\' && i + 1 < cmdLine.size()) {
            char next = cmdLine[i + 1];
            if (next == '"' || next == '\\') {
                current.push_back(next);
                i++;
                inToken = true;
                continue;
            }
        }
        if (c == '"' && !inSingle) {
            inDouble = !inDouble;
            inToken = true;
            continue;
        }
        if (c == '\'' && !inDouble) {
            inSingle = !inSingle;
            inToken = true;
            continue;
        }
        current.push_back(c);
        inToken = true;
    }
    if (inSingle || inDouble) {
        error = "Unterminated quote in .ini command line";
        return false;
    }
    if (inToken) {
        tokens.push_back(current);
    }
    return true;
}

static std::string resolveExecutablePath(const char *argv0) {
    char selfBuf[PATH_MAX];
    ssize_t len = readlink("/proc/self/exe", selfBuf, sizeof(selfBuf) - 1);
    if (len > 0 && len < static_cast<ssize_t>(sizeof(selfBuf) - 1)) {
        selfBuf[len] = '\0';
        char resolved[PATH_MAX];
        if (realpath(selfBuf, resolved) != nullptr) {
            return std::string(resolved);
        }
        return std::string(selfBuf);
    }
    char resolved[PATH_MAX];
    if (argv0 != nullptr && realpath(argv0, resolved) != nullptr) {
        return std::string(resolved);
    }
    return argv0 != nullptr ? std::string(argv0) : std::string("Datasheet");
}

int main(int argc, char **argv) {
    std::string exePath = resolveExecutablePath(argc > 0 ? argv[0] : nullptr);
    std::vector<char> dirBuf(exePath.begin(), exePath.end());
    dirBuf.push_back('\0');
    std::string exeDir(dirname(dirBuf.data()));

    std::vector<char> baseBuf(exePath.begin(), exePath.end());
    baseBuf.push_back('\0');
    std::string exeName(basename(baseBuf.data()));

    if (chdir(exeDir.c_str()) != 0) {
        std::cerr << "Unable to change directory to " << exeDir << ": " << std::strerror(errno) << std::endl;
        return 11;
    }

    std::string iniFileName = "lib/" + exeName + ".ini";
    std::ifstream configFile(iniFileName);
    if (!configFile.good()) {
        iniFileName = "lib/Datasheet.ini";
        configFile.clear();
        configFile.open(iniFileName);
    }

    std::string cmd((std::istreambuf_iterator<char>(configFile)), std::istreambuf_iterator<char>());
    std::vector<std::string> tokens;
    std::string parseError;
    if (!parseCommandLine(cmd, tokens, parseError)) {
        std::cerr << "Invalid .ini file (" << iniFileName << "): " << parseError << std::endl;
        return 10;
    }
    if (tokens.empty()) {
        std::cerr << "Missing or damaged .ini file: unable to read " << iniFileName << std::endl;
        return 10;
    }

    if (shouldSuppressSplash(argc, argv)) {
        tokens.erase(
                std::remove_if(tokens.begin(), tokens.end(), [](const std::string &tok) {
                    std::string lower = toLowerCopy(tok);
                    return lower.rfind("-splash:", 0) == 0;
                }),
                tokens.end());
    }

    for (int i = 1; i < argc; i++) {
        tokens.emplace_back(argv[i]);
    }

    std::vector<char *> execArgs;
    execArgs.reserve(tokens.size() + 1);
    for (auto &token : tokens) {
        execArgs.push_back(const_cast<char *>(token.c_str()));
    }
    execArgs.push_back(nullptr);

    execvp(execArgs[0], execArgs.data());
    std::cerr << "Unable to launch " << execArgs[0] << ": " << std::strerror(errno) << std::endl;
    return 127;
}
