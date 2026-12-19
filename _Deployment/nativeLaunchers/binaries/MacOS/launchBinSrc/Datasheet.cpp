// Datasheet native launcher for macOS.

#include <algorithm>
#include <cctype>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <libgen.h>
#include <limits.h>
#include <mach-o/dyld.h>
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
    uint32_t size = 0;
    _NSGetExecutablePath(nullptr, &size);
    std::string raw(size, '\0');
    if (_NSGetExecutablePath(&raw[0], &size) == 0) {
        char resolved[PATH_MAX];
        if (realpath(raw.c_str(), resolved) != nullptr) {
            return std::string(resolved);
        }
        return std::string(raw.c_str());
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

    auto tryOpenIni = [](const std::string &baseDir, const std::string &name, std::string &foundPath) -> std::string {
        std::string candidates[2] = {
            baseDir + "lib/" + name + ".ini",
            baseDir + "lib/Datasheet.ini"
        };
        for (const auto &candidate : candidates) {
            std::ifstream configFile(candidate);
            if (configFile.good()) {
                std::string content((std::istreambuf_iterator<char>(configFile)), std::istreambuf_iterator<char>());
                if (!content.empty()) {
                    foundPath = candidate;
                    return content;
                }
            }
        }
        return "";
    };

    std::string iniFileName;
    std::string cmd = tryOpenIni("", exeName, iniFileName);
    if (cmd.empty()) {
        cmd = tryOpenIni("../app/", exeName, iniFileName);
        if (!cmd.empty() && chdir("../app") != 0) {
            std::cerr << "Unable to change directory to ../app: " << std::strerror(errno) << std::endl;
            return 11;
        }
    }

    std::vector<std::string> tokens;
    std::string parseError;
    if (!parseCommandLine(cmd, tokens, parseError)) {
        std::cerr << "Invalid .ini file (" << iniFileName << "): " << parseError << std::endl;
        return 10;
    }
    if (tokens.empty()) {
        std::cerr << "Missing or damaged .ini file for " << exeName << std::endl;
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
        if (std::strncmp(argv[i], "-psn_", 5) == 0) {
            continue;
        }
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
