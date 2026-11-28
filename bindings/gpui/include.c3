module gpui;

// Public entry point for the C3 GPUI binding.
//
// Applications import this module:
//
//     import gpui;
//
// The fluent Element API lives in api/*.c3, the render arena in protocol/*.c3,
// the application lifecycle in runtime/*.c3, and the exact native contract in
// abi/*.c3.

const String GPUI_C3_VERSION = "0.1.0";