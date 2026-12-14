CXX ?= g++
CXXFLAGS ?= -std=c++17 -O2 -Wall -Werror

Datasheet: Datasheet.cpp
	$(CXX) $(CXXFLAGS) Datasheet.cpp -no-pie -o Datasheet
	strip Datasheet

clean:
	rm -f Datasheet
