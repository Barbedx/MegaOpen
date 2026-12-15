// docs/screen-profile.schema-2.json, verbatim (test_screens compares the two).
R"json({
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$id": "https://github.com/Barbedx/MegaOpen/blob/master/docs/screen-profile.schema-2.json",
  "title": "MegaOpen screen profiles, schema 2",
  "description": "Schema 1 plus: a set of pictures a screen (`pictures`), pictures made from live values (`gen:*` layers), open scene and bitmap names, {media.dur}. The words are in docs/screen-profile-2.md. Every schema-1 profile is a schema-2 profile.",
  "type": "object",
  "required": [
    "kind",
    "schema",
    "profiles"
  ],
  "additionalProperties": false,
  "properties": {
    "kind": {
      "const": "megaopen-screen-profiles"
    },
    "schema": {
      "const": 2
    },
    "affaDisplay": {
      "type": "string",
      "description": "The library tag the editor built the profiles against, e.g. v2.2.0. Informative."
    },
    "profiles": {
      "type": "array",
      "items": {
        "$ref": "#/$defs/profile"
      }
    }
  },
  "$defs": {
    "profile": {
      "type": "object",
      "required": [
        "id",
        "mode",
        "lines"
      ],
      "additionalProperties": false,
      "properties": {
        "id": {
          "type": "string",
          "pattern": "^[a-z][a-z0-9_]{0,23}$",
          "description": "The profile's key: a Cfg::ScreenMode id (music, car, street, box_engine...) replaces that screen, any other id is a screen of the owner's."
        },
        "name": {
          "type": "string",
          "maxLength": 40
        },
        "mode": {
          "enum": [
            "text",
            "street",
            "info",
            "box",
            "full",
            "msgbox",
            "menu",
            "list",
            "speller",
            "code",
            "clock"
          ]
        },
        "lines": {
          "type": "array",
          "maxItems": 10,
          "items": {
            "$ref": "#/$defs/line"
          }
        },
        "picture": {
          "$ref": "#/$defs/picture"
        },
        "options": {
          "$ref": "#/$defs/options"
        },
        "popup": {
          "$ref": "#/$defs/popup"
        },
        "timing": {
          "$ref": "#/$defs/timing"
        },
        "pictures": {
          "type": "array",
          "maxItems": 8,
          "items": {
            "$ref": "#/$defs/picture"
          },
          "description": "The pictures this screen can show, the first one first; the owner steps through them. Instead of `picture` (a profile has one or the other)."
        }
      }
    },
    "line": {
      "type": "object",
      "required": [
        "text"
      ],
      "additionalProperties": false,
      "properties": {
        "text": {
          "type": "string",
          "maxLength": 96,
          "description": "Literal text with placeholders: {signal}, {signal:N}, {signal:num}, {signal:label}, {signal:row}, {media.title|artist|album|pos|dur}, {clock}, {XX} a raw panel byte (two hex digits)."
        },
        "anim": {
          "enum": [
            "static",
            "left",
            "right",
            "ping"
          ],
          "default": "static"
        },
        "stepMs": {
          "type": "integer",
          "minimum": 500,
          "maximum": 10000,
          "default": 700,
          "description": "One cell every stepMs."
        },
        "leadMs": {
          "type": "integer",
          "minimum": 0,
          "maximum": 10000,
          "default": 1200,
          "description": "The start position is held this long."
        },
        "blink": {
          "type": "boolean",
          "default": false
        },
        "blinkMs": {
          "type": "integer",
          "minimum": 500,
          "maximum": 10000,
          "default": 500,
          "description": "Shown blinkMs, hidden blinkMs."
        }
      }
    },
    "picture": {
      "type": "object",
      "required": [
        "layers"
      ],
      "additionalProperties": false,
      "properties": {
        "layers": {
          "type": "array",
          "maxItems": 8,
          "items": {
            "$ref": "#/$defs/layer"
          },
          "description": "Bottom first. Empty = no picture."
        },
        "caption": {
          "type": "string",
          "maxLength": 32,
          "description": "The picture header's text field, 5 cells after placeholders ({batt_v:5})."
        },
        "number": {
          "type": "integer",
          "minimum": 1,
          "maximum": 255,
          "description": "The header's number field (mode 2); never seen on glass."
        },
        "layout": {
          "enum": [
            "guidance",
            "plain",
            "boot"
          ],
          "description": "The header's layout byte: 12, 10, 01. Default: the mode's own."
        },
        "name": {
          "type": "string",
          "maxLength": 16,
          "description": "The picture's name in a set, for the page and the menu."
        }
      }
    },
    "layer": {
      "type": "object",
      "required": [
        "src"
      ],
      "additionalProperties": false,
      "properties": {
        "src": {
          "type": "string",
          "pattern": "^(oem:box:[0-7]|oem:block:(1[0-5][0-9]|160|[1-9]?[0-9])|icon:(thermometer|battery|fuel|gauge|play|pause|clock)|scene:[a-z0-9_]{1,16}|bmp:[a-z0-9_]{1,16}|gen:tiles|raw:[0-9A-Fa-f]{576})$"
        },
        "blend": {
          "enum": [
            "copy",
            "or",
            "xor",
            "and"
          ],
          "default": "or",
          "description": "How the layer meets the ones under it. The first layer is always copy."
        },
        "tiles": {
          "type": "array",
          "maxItems": 6,
          "description": "gen:tiles: the pairs, top first.",
          "items": {
            "type": "object",
            "required": [
              "icon",
              "text"
            ],
            "additionalProperties": false,
            "properties": {
              "icon": {
                "enum": [
                  "temp",
                  "fuel",
                  "batt",
                  "cool",
                  "speed",
                  "rpm",
                  "range",
                  "cons",
                  "cabin",
                  "clock",
                  "none"
                ]
              },
              "text": {
                "type": "string",
                "maxLength": 24,
                "description": "6 cells after placeholders."
              }
            }
          }
        }
      }
    },
    "options": {
      "type": "object",
      "additionalProperties": false,
      "properties": {
        "icons": {
          "type": "array",
          "uniqueItems": true,
          "items": {
            "enum": [
              "news",
              "news_arrow",
              "ta",
              "ta_arrow",
              "af",
              "af_arrow",
              "mode"
            ]
          },
          "description": "text: the lit header icons."
        },
        "source": {
          "enum": [
            "none",
            "manu",
            "preset"
          ],
          "description": "text: the source label byte FF / DF / FD."
        },
        "format": {
          "type": "integer",
          "minimum": 0,
          "maximum": 255,
          "description": "text: the format byte (0x60 plain, 0x31 frequency, 0x71)."
        },
        "prefix": {
          "type": "string",
          "maxLength": 14,
          "description": "street: the prefix field (\">\" the current street)."
        },
        "selected": {
          "type": "integer",
          "minimum": -1,
          "maximum": 9,
          "description": "info, menu, list, msgbox: the highlighted row or button; -1 none."
        },
        "header": {
          "enum": [
            "picture",
            "guidance"
          ],
          "description": "box: the header's form, 21 05 FF 50 90 49 with its own picture, or FF 01 00 49 beside the guidance picture."
        },
        "title": {
          "type": "string",
          "maxLength": 26,
          "description": "menu, list, speller: the header row (speller: 14)."
        },
        "glyph": {
          "type": "integer",
          "minimum": 0,
          "maximum": 255,
          "description": "menu, list: the panel's glyph of the selected row; 0x80 none."
        },
        "thumb": {
          "type": "integer",
          "minimum": 0,
          "maximum": 88,
          "description": "menu: the scroll thumb, 0 none, 0x10..0x58. list: computed."
        },
        "arrows": {
          "enum": [
            "none",
            "up",
            "down",
            "both"
          ],
          "description": "menu, list: the scroll arrows."
        },
        "buttons": {
          "type": "array",
          "maxItems": 2,
          "items": {
            "type": "string",
            "maxLength": 6
          },
          "description": "msgbox: the button labels."
        },
        "charset": {
          "type": "array",
          "maxItems": 2,
          "items": {
            "type": "string",
            "maxLength": 29
          },
          "description": "speller: the character rows."
        },
        "keys": {
          "type": "array",
          "maxItems": 8,
          "items": {
            "type": "string",
            "maxLength": 5
          },
          "description": "speller: the soft keys."
        },
        "cursor": {
          "type": "integer",
          "minimum": 0,
          "maximum": 71,
          "description": "speller: the cursor byte; code: the blinking digit's position 0..3."
        }
      }
    },
    "popup": {
      "type": "object",
      "required": [
        "text"
      ],
      "additionalProperties": false,
      "properties": {
        "text": {
          "type": "string",
          "maxLength": 48,
          "description": "16 cells after placeholders."
        },
        "ms": {
          "type": "integer",
          "minimum": 0,
          "maximum": 60000,
          "default": 0,
          "description": "Closed (54 03) after ms; 0 = stays with the screen."
        }
      }
    },
    "timing": {
      "type": "object",
      "additionalProperties": false,
      "properties": {
        "textMs": {
          "type": "integer",
          "minimum": 500,
          "maximum": 60000,
          "default": 500,
          "description": "The least time between two text sends of this screen."
        },
        "pictureMs": {
          "type": "integer",
          "minimum": 125,
          "maximum": 60000,
          "default": 125,
          "description": "A moving picture (scene:*) is sent this often."
        },
        "refreshMs": {
          "type": "integer",
          "minimum": 1000,
          "maximum": 600000,
          "default": 10000,
          "description": "An unchanged screen is sent again this often."
        }
      }
    }
  }
}
)json"
