// Datasheet native launcher for Windows.

#include "pch.h"
#include <windows.h>
#include <stdio.h>
#include <shellapi.h>
#include <direct.h>
#include <string>
#include <fstream>
#include <streambuf>
#include <vector>
#include <cwctype>
#include "resource.h"

static std::wstring toLowerWide(const std::wstring& s) {
	std::wstring out(s);
	for (wchar_t& c : out) {
		c = static_cast<wchar_t>(towlower(c));
	}
	return out;
}

static bool envEqualsIgnoreCaseW(const wchar_t* name, const wchar_t* expected) {
	wchar_t* val = NULL;
	_wdupenv_s(&val, NULL, name);
	if (val == NULL) {
		return false;
	}
	bool match = toLowerWide(std::wstring(val)) == expected;
	free(val);
	return match;
}

static bool shouldSuppressSplash(LPWSTR* argv, int argc) {
	if (envEqualsIgnoreCaseW(L"DATASHEET_OPEN_BROWSER", L"false")
		|| envEqualsIgnoreCaseW(L"DATASHEET_MCP_STDIO", L"true")
		|| envEqualsIgnoreCaseW(L"DATASHEET_SPLASH", L"false")) {
		return true;
	}
	for (int i = 1; i < argc; i++) {
		std::wstring arg = toLowerWide(std::wstring(argv[i]));
		if (arg == L"--noopen" || arg == L"--no-open"
			|| arg == L"--no-splash" || arg == L"--nosplash"
			|| arg == L"--mcp-stdio"
			|| arg == L"--version" || arg == L"-v"
			|| arg == L"--help" || arg == L"-h" || arg == L"-?") {
			return true;
		}
	}
	return false;
}

static std::wstring stripSplashTokens(const std::wstring& cmdLine) {
	std::wstring result;
	size_t i = 0;
	const size_t n = cmdLine.size();
	while (i < n) {
		while (i < n && (cmdLine[i] == L' ' || cmdLine[i] == L'\t')) {
			i++;
		}
		if (i >= n) {
			break;
		}
		size_t start = i;
		bool inQuotes = false;
		while (i < n && (inQuotes || (cmdLine[i] != L' ' && cmdLine[i] != L'\t'))) {
			if (cmdLine[i] == L'"') {
				inQuotes = !inQuotes;
			}
			i++;
		}
		std::wstring token = cmdLine.substr(start, i - start);
		std::wstring lower = toLowerWide(token);
		if (lower.rfind(L"-splash:", 0) == 0 || lower.rfind(L"\"-splash:", 0) == 0) {
			continue;
		}
		if (!result.empty()) {
			result.push_back(L' ');
		}
		result += token;
	}
	return result;
}

static HANDLE gChildProcess = NULL;

LRESULT CALLBACK WindowProc(_In_ HWND hwnd, _In_ UINT uMsg, _In_ WPARAM wParam, _In_ LPARAM lParam) {
	switch (uMsg)
	{
	case WM_CREATE:
		return 0;

	case WM_PAINT:
		return 0;

	case WM_SIZE:
		return 0;

	case WM_CLOSE:
		if (gChildProcess != NULL) {
			TerminateProcess(gChildProcess, 0);
		}
		DestroyWindow(hwnd);
		return 0;

	case WM_DESTROY:
		PostQuitMessage(0);
		return 0;

	default:
		return DefWindowProc(hwnd, uMsg, wParam, lParam);
	}
}

HWND createHiddenWindow(HINSTANCE hInstance, const std::wstring& appName) {
	std::wstring className = appName + L"NullWin";

	WNDCLASSW wc = { };
	wc.lpfnWndProc = WindowProc;
	wc.hInstance = hInstance;
	wc.lpszClassName = className.c_str();
	wc.hIcon = LoadIconW(hInstance, MAKEINTRESOURCEW(IDI_ICON1));

	RegisterClassW(&wc);

	HWND hwnd = CreateWindowExW(
		0,
		className.c_str(),
		appName.c_str(),
		WS_POPUP | WS_SYSMENU,
		0, 0, 0, 0,
		NULL,
		NULL,
		hInstance,
		NULL
	);
	if (hwnd == NULL)
		return NULL;

	ShowWindow(hwnd, SW_SHOWMINIMIZED);
	return hwnd;
}

static std::wstring utf8ToWide(const std::string& s) {
	if (s.empty())
		return std::wstring();
	int len = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), NULL, 0);
	std::wstring out(len, L'\0');
	MultiByteToWideChar(CP_UTF8, 0, s.c_str(), (int)s.size(), &out[0], len);
	return out;
}

static std::wstring trimWide(const std::wstring& s) {
	size_t start = s.find_first_not_of(L" \t\r\n");
	if (start == std::wstring::npos)
		return L"";
	size_t end = s.find_last_not_of(L" \t\r\n");
	return s.substr(start, end - start + 1);
}

int APIENTRY wWinMain(_In_ HINSTANCE hInstance, _In_opt_ HINSTANCE hPrevInstance, _In_ LPWSTR lpCmdLine, _In_ int nCmdShow)
{
	SECURITY_ATTRIBUTES sa;
	sa.nLength = sizeof(sa);
	sa.lpSecurityDescriptor = NULL;
	sa.bInheritHandle = TRUE;

	wchar_t modulePath[MAX_PATH];
	DWORD moduleLen = GetModuleFileNameW(NULL, modulePath, MAX_PATH);
	if (moduleLen == 0 || moduleLen >= MAX_PATH) {
		MessageBoxW(NULL, L"Unable to resolve executable path", L"Error", MB_OK | MB_ICONERROR);
		return 10;
	}

	std::wstring exeFull(modulePath, moduleLen);
	size_t lastSlash = exeFull.find_last_of(L"\\/");
	std::wstring exeDir = (lastSlash == std::wstring::npos) ? L"." : exeFull.substr(0, lastSlash);
	std::wstring exeFile = (lastSlash == std::wstring::npos) ? exeFull : exeFull.substr(lastSlash + 1);
	size_t dotPos = exeFile.find_last_of(L'.');
	std::wstring appName = (dotPos == std::wstring::npos) ? exeFile : exeFile.substr(0, dotPos);
	if (appName.empty()) {
		appName = L"Datasheet";
	}

	_wchdir(exeDir.c_str());

	LPWSTR* szArgList;
	int argCount;
	szArgList = CommandLineToArgvW(GetCommandLineW(), &argCount);
	if (szArgList == NULL) {
		MessageBoxW(NULL, L"Unable to parse command line", L"Error", MB_OK | MB_ICONERROR);
		return 10;
	}

	wchar_t* userProfile = NULL;
	_wdupenv_s(&userProfile, NULL, L"USERPROFILE");
	std::wstring userPath = userProfile != NULL ? std::wstring(userProfile) : exeDir;
	if (userProfile != NULL) {
		free(userProfile);
	}
	std::wstring logFilePath = userPath + L"\\" + appName + L".log";

	DWORD mode = FILE_SHARE_WRITE | FILE_SHARE_READ;
	HANDLE hLog = CreateFileW(logFilePath.c_str(), GENERIC_WRITE, mode, &sa, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);

	PROCESS_INFORMATION pi;
	STARTUPINFOW si;
	DWORD flags = CREATE_NO_WINDOW;

	ZeroMemory(&pi, sizeof(PROCESS_INFORMATION));
	ZeroMemory(&si, sizeof(STARTUPINFOW));
	si.cb = sizeof(STARTUPINFOW);
	si.dwFlags |= STARTF_USESTDHANDLES;
	si.hStdInput = NULL;
	si.hStdError = hLog;
	si.hStdOutput = hLog;

	std::wstring iniFileName = L"lib\\" + appName + L".ini";
	std::ifstream configfile(iniFileName);
	if (!configfile.good()) {
		iniFileName = L"lib\\Datasheet.ini";
		configfile.clear();
		configfile.open(iniFileName);
	}
	std::string cmdUtf8((std::istreambuf_iterator<char>(configfile)), std::istreambuf_iterator<char>());
	std::wstring cmd = trimWide(utf8ToWide(cmdUtf8));

	if (cmd.empty()) {
		MessageBoxW(NULL, (std::wstring(L"Unable to find ") + iniFileName).c_str(), L"Missing or Damaged .ini File", MB_OK | MB_ICONERROR);
		LocalFree(szArgList);
		if (hLog != INVALID_HANDLE_VALUE) CloseHandle(hLog);
		return 10;
	}

	if (shouldSuppressSplash(szArgList, argCount)) {
		cmd = stripSplashTokens(cmd);
	}

	std::wstring args;
	for (int i = 1; i < argCount; i++) {
		args += std::wstring(L" \"") + std::wstring(szArgList[i]) + std::wstring(L"\"");
	}
	LocalFree(szArgList);

	std::wstring fullCmd = cmd + args;
	std::vector<wchar_t> cmdBuf(fullCmd.begin(), fullCmd.end());
	cmdBuf.push_back(L'\0');

	if (CreateProcessW(NULL, cmdBuf.data(), NULL, NULL, TRUE, flags, NULL, NULL, &si, &pi)) {
		gChildProcess = pi.hProcess;
		createHiddenWindow(hInstance, appName);

		int running = 1;
		while (running) {
			DWORD exitCode;
			if (GetExitCodeProcess(pi.hProcess, &exitCode)) {
				if (exitCode != STILL_ACTIVE) {
					running = 0;
					PostQuitMessage(0);
				}
			}
			MSG msg;
			while (PeekMessageW(&msg, NULL, 0, 0, PM_REMOVE) > 0) {
				if (msg.message == WM_QUIT) {
					running = 0;
				}
				TranslateMessage(&msg);
				DispatchMessageW(&msg);
			}
			Sleep(100);
		}

		gChildProcess = NULL;
		CloseHandle(pi.hProcess);
		CloseHandle(pi.hThread);
		if (hLog != INVALID_HANDLE_VALUE) CloseHandle(hLog);
		return 0;
	}

	if (hLog != INVALID_HANDLE_VALUE) CloseHandle(hLog);
	MessageBoxW(NULL, fullCmd.c_str(), L"Unable to Launch", MB_OK | MB_ICONERROR);
	return -1;
}
