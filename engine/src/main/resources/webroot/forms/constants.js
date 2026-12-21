export const FORM_WIDGET_TYPES = [
    "LABEL",
    "TEXT_INPUT",
    "TEXT_AREA",
    "NUMBER_INPUT",
    "CHECKBOX",
    "TOGGLE",
    "SELECT",
    "RADIO_GROUP",
    "DATE_PICKER",
    "DATETIME_PICKER",
    "UUID_INPUT",
    "JSON_EDITOR",
    "FILE_INPUT",
    "BUTTON",
    "IMAGE",
    "DIVIDER",
    "CUSTOM",
    "COMPUTED",
    "LOOKUP",
    "SLIDER",
    "RATING",
    "BADGE",
    "PROGRESS"
];

export const PALETTE_WIDGETS = [
    { type: "TEXT_INPUT", label: "Text", icon: "Aa" },
    { type: "TEXT_AREA", label: "Area", icon: "¶" },
    { type: "NUMBER_INPUT", label: "Number", icon: "#" },
    { type: "SELECT", label: "Select", icon: "▾" },
    { type: "LOOKUP", label: "Lookup", icon: "🔗" },
    { type: "CHECKBOX", label: "Check", icon: "☑" },
    { type: "TOGGLE", label: "Toggle", icon: "◐" },
    { type: "DATE_PICKER", label: "Date", icon: "📅" },
    { type: "DATETIME_PICKER", label: "DateTime", icon: "🕒" },
    { type: "SLIDER", label: "Slider", icon: "━●" },
    { type: "RATING", label: "Rating", icon: "★" },
    { type: "COMPUTED", label: "Formula", icon: "fx" },
    { type: "BADGE", label: "Badge", icon: "●" },
    { type: "PROGRESS", label: "Progress", icon: "▰" },
    { type: "LABEL", label: "Label", icon: "T" },
    { type: "BUTTON", label: "Button", icon: "▶" },
    { type: "DIVIDER", label: "Divider", icon: "—" }
];

export const SIZE_UNITS = ["FR", "PX", "PERCENT", "AUTO"];
export const ACTION_TYPES = ["SUBMIT", "NEW", "DUPLICATE", "RESET", "DELETE", "REFRESH", "PRINT", "SET_FIELDS", "CALL_ENDPOINT", "RUN_UPDATE", "OPEN_FORM", "OPEN_URI", "CODE_BEHIND"];
export const CODE_BEHIND_EVENTS = [
    "FORM_OPEN",
    "FORM_LOAD",
    "RECORD_CURRENT",
    "RECORD_NEW",
    "FIELD_CHANGE",
    "FIELD_BLUR",
    "WIDGET_CLICK",
    "BEFORE_SAVE",
    "AFTER_SAVE",
    "BEFORE_DELETE",
    "AFTER_DELETE",
    "PARAMS_CHANGED",
    "CUSTOM"
];
