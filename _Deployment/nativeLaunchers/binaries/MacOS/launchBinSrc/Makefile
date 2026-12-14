CXX ?= clang++
ARCH_FLAGS ?= -arch arm64 -arch x86_64
CXXFLAGS ?= -std=c++17 -O2 -Wall -Werror -mmacosx-version-min=11.0 $(ARCH_FLAGS)

Datasheet: Datasheet.cpp
	$(CXX) $(CXXFLAGS) Datasheet.cpp -o Datasheet
	strip Datasheet

clean:
	rm -f Datasheet
