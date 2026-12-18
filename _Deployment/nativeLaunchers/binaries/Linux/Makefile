HOST_RAW_ARCH := $(shell uname -m)
ifeq ($(HOST_RAW_ARCH),aarch64)
  HOST_ARCH := aarch64
else ifeq ($(HOST_RAW_ARCH),arm64)
  HOST_ARCH := aarch64
else
  HOST_ARCH := x64
endif

ARCH ?= $(HOST_ARCH)

ifneq ($(filter undefined default,$(origin CXX)),)
  ifeq ($(ARCH),$(HOST_ARCH))
    CXX := g++
  else ifeq ($(ARCH),aarch64)
    CXX := aarch64-linux-gnu-g++
  else ifeq ($(ARCH),x64)
    CXX := x86_64-linux-gnu-g++
  else
    $(error Unsupported Linux ARCH: $(ARCH))
  endif
endif

ifneq ($(filter undefined default,$(origin STRIP)),)
  ifeq ($(ARCH),$(HOST_ARCH))
    STRIP := strip
  else ifeq ($(ARCH),aarch64)
    STRIP := aarch64-linux-gnu-strip
  else ifeq ($(ARCH),x64)
    STRIP := x86_64-linux-gnu-strip
  endif
endif

CXXFLAGS ?= -std=c++17 -O2 -Wall -Werror
TARGET := $(ARCH)/Datasheet

$(TARGET): Datasheet.cpp
	mkdir -p $(ARCH)
	$(CXX) $(CXXFLAGS) Datasheet.cpp -no-pie -o $(TARGET)
	$(STRIP) $(TARGET)

clean:
	rm -rf x64 aarch64 Datasheet
