// docs/screen-profiles.default.json, verbatim (test_screens compares the two): the screens a
// board has with no /cfg/screens.json of its own.
R"json({
 "kind": "megaopen-screen-profiles",
 "schema": 2,
 "affaDisplay": "v2.2.0",
 "profiles": [
  {
   "id": "street",
   "name": "street: автор – альбом / трек",
   "mode": "street",
   "lines": [
    {
     "text": "{media.artist} - {media.album}",
     "anim": "left",
     "stepMs": 1400
    },
    {
     "text": "{media.title}",
     "anim": "left",
     "stepMs": 700
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "scene:beat"
     }
    ],
    "caption": "{media.pos}",
    "layout": "guidance"
   },
   "options": {
    "prefix": ""
   }
  },
  {
   "id": "street_progress",
   "name": "street: те саме, обидва часи в картинці",
   "mode": "street",
   "lines": [
    {
     "text": "{media.artist} - {media.album}",
     "anim": "left",
     "stepMs": 1400
    },
    {
     "text": "{media.title}",
     "anim": "left",
     "stepMs": 700
    }
   ],
   "options": {
    "prefix": ""
   },
   "pictures": [
    {
     "name": "media",
     "layers": [
      {
       "src": "scene:media"
      }
     ],
     "layout": "guidance"
    },
    {
     "name": "beat",
     "layers": [
      {
       "src": "scene:beat"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    },
    {
     "name": "tape",
     "layers": [
      {
       "src": "scene:tape"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    },
    {
     "name": "waterfall",
     "layers": [
      {
       "src": "scene:waterfall"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    },
    {
     "name": "pulse",
     "layers": [
      {
       "src": "scene:pulse"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    },
    {
     "name": "fireworks",
     "layers": [
      {
       "src": "scene:fireworks"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    },
    {
     "name": "abduction",
     "layers": [
      {
       "src": "scene:abduction"
      }
     ],
     "caption": "{media.pos}",
     "layout": "guidance"
    }
   ]
  },
  {
   "id": "box",
   "name": "box: медіа, 3 рядки, набір анімацій",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "{media.title}",
     "anim": "left",
     "stepMs": 700
    },
    {
     "text": "{media.artist}",
     "anim": "ping",
     "stepMs": 1000
    },
    {
     "text": "{media.album}",
     "anim": "left",
     "stepMs": 1400
    }
   ],
   "pictures": [
    {
     "name": "tape",
     "layers": [
      {
       "src": "scene:tape"
      }
     ]
    },
    {
     "name": "vu",
     "layers": [
      {
       "src": "scene:vu"
      }
     ]
    },
    {
     "name": "media",
     "layers": [
      {
       "src": "scene:media"
      }
     ]
    },
    {
     "name": "beat",
     "layers": [
      {
       "src": "scene:beat"
      }
     ]
    },
    {
     "name": "scope",
     "layers": [
      {
       "src": "scene:scope"
      }
     ]
    },
    {
     "name": "ring",
     "layers": [
      {
       "src": "scene:ring"
      }
     ]
    },
    {
     "name": "fire",
     "layers": [
      {
       "src": "scene:fire"
      }
     ]
    },
    {
     "name": "warp",
     "layers": [
      {
       "src": "scene:warp"
      }
     ]
    }
   ]
  },
  {
   "id": "box_media_time",
   "name": "box: трек / автор / 1:23 / 3:45",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "{media.title}",
     "anim": "left",
     "stepMs": 700
    },
    {
     "text": "{media.artist}",
     "anim": "left",
     "stepMs": 1400
    },
    {
     "text": "{media.pos} / {media.dur}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "scene:tape"
     }
    ]
   }
  },
  {
   "id": "box_climate",
   "name": "box_climate: CLIMATE",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "CLIMATE {out_temp}"
    },
    {
     "text": "Cabin now {cabin_temp:5}"
    },
    {
     "text": "Set {clim_set:5} Fan {clim_blower:num}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:thermometer"
     }
    ]
   }
  },
  {
   "id": "box_fuel",
   "name": "box_fuel: FUEL",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "FUEL"
    },
    {
     "text": "Left {fuel_level} {range_calc}"
    },
    {
     "text": "L/100 {cons_inst:num}/{cons_avg:num}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:fuel"
     }
    ]
   }
  },
  {
   "id": "box_engine",
   "name": "box_engine: ENGINE + батарея",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "ENGINE"
    },
    {
     "text": "Eng {eng_temp} In {intake_temp}"
    },
    {
     "text": "{batt_v:row}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:battery"
     }
    ]
   }
  },
  {
   "id": "general",
   "name": "general: усе в дорозі, цифри в картинці",
   "mode": "box",
   "options": {
    "header": "picture"
   },
   "lines": [
    {
     "text": "MEGANE {clock}"
    },
    {
     "text": "{range_calc:row}"
    },
    {
     "text": "Avg {cons_avg:num} L/100"
    }
   ],
   "pictures": [
    {
     "name": "4 пари",
     "layers": [
      {
       "src": "gen:tiles",
       "tiles": [
        {
         "icon": "temp",
         "text": "{out_temp:num}°"
        },
        {
         "icon": "fuel",
         "text": "{fuel_level:num}L"
        },
        {
         "icon": "cool",
         "text": "{eng_temp:num}°"
        },
        {
         "icon": "batt",
         "text": "{batt_v:5}"
        }
       ]
      }
     ]
    },
    {
     "name": "6 пар",
     "layers": [
      {
       "src": "gen:tiles",
       "tiles": [
        {
         "icon": "temp",
         "text": "{out_temp:num}°"
        },
        {
         "icon": "fuel",
         "text": "{fuel_level:num}L"
        },
        {
         "icon": "cool",
         "text": "{eng_temp:num}°"
        },
        {
         "icon": "batt",
         "text": "{batt_v:5}"
        },
        {
         "icon": "range",
         "text": "{range_calc:num}"
        },
        {
         "icon": "cons",
         "text": "{cons_avg:num}"
        }
       ]
      }
     ]
    },
    {
     "name": "3 великі",
     "layers": [
      {
       "src": "gen:tiles",
       "tiles": [
        {
         "icon": "temp",
         "text": "{out_temp:num}°"
        },
        {
         "icon": "fuel",
         "text": "{fuel_level:num}L"
        },
        {
         "icon": "cool",
         "text": "{eng_temp:num}°"
        }
       ]
      }
     ]
    },
    {
     "name": "градусник",
     "layers": [
      {
       "src": "icon:thermometer"
      }
     ]
    },
    {
     "name": "cow_ufo",
     "layers": [
      {
       "src": "bmp:cow_ufo"
      }
     ]
    },
    {
     "name": "sunflower",
     "layers": [
      {
       "src": "bmp:sunflower"
      }
     ]
    },
    {
     "name": "night_road",
     "layers": [
      {
       "src": "bmp:night_road"
      }
     ]
    },
    {
     "name": "tryzub_heart",
     "layers": [
      {
       "src": "bmp:tryzub_heart"
      }
     ]
    }
   ]
  },
  {
   "id": "calib_caption",
   "name": "калібрування підпису, y0",
   "mode": "street",
   "lines": [
    {
     "text": "CAPTION y0"
    },
    {
     "text": "read 12345678"
    }
   ],
   "options": {
    "prefix": ""
   },
   "pictures": [
    {
     "name": "x0",
     "layers": [
      {
       "src": "scene:captail_x0_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x1",
     "layers": [
      {
       "src": "scene:captail_x1_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x2",
     "layers": [
      {
       "src": "scene:captail_x2_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x3",
     "layers": [
      {
       "src": "scene:captail_x3_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x4",
     "layers": [
      {
       "src": "scene:captail_x4_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x5",
     "layers": [
      {
       "src": "scene:captail_x5_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x6",
     "layers": [
      {
       "src": "scene:captail_x6_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x7",
     "layers": [
      {
       "src": "scene:captail_x7_z"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    }
   ]
  },
  {
   "id": "calib_caption_up",
   "name": "калібрування підпису, y-1",
   "mode": "street",
   "lines": [
    {
     "text": "CAPTION y-1"
    },
    {
     "text": "read 12345678"
    }
   ],
   "options": {
    "prefix": ""
   },
   "pictures": [
    {
     "name": "x0",
     "layers": [
      {
       "src": "scene:captail_x0_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x1",
     "layers": [
      {
       "src": "scene:captail_x1_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x2",
     "layers": [
      {
       "src": "scene:captail_x2_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x3",
     "layers": [
      {
       "src": "scene:captail_x3_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x4",
     "layers": [
      {
       "src": "scene:captail_x4_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x5",
     "layers": [
      {
       "src": "scene:captail_x5_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x6",
     "layers": [
      {
       "src": "scene:captail_x6_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x7",
     "layers": [
      {
       "src": "scene:captail_x7_m"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    }
   ]
  },
  {
   "id": "calib_caption_dn",
   "name": "калібрування підпису, y+1",
   "mode": "street",
   "lines": [
    {
     "text": "CAPTION y+1"
    },
    {
     "text": "read 12345678"
    }
   ],
   "options": {
    "prefix": ""
   },
   "pictures": [
    {
     "name": "x0",
     "layers": [
      {
       "src": "scene:captail_x0_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x1",
     "layers": [
      {
       "src": "scene:captail_x1_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x2",
     "layers": [
      {
       "src": "scene:captail_x2_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x3",
     "layers": [
      {
       "src": "scene:captail_x3_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x4",
     "layers": [
      {
       "src": "scene:captail_x4_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x5",
     "layers": [
      {
       "src": "scene:captail_x5_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x6",
     "layers": [
      {
       "src": "scene:captail_x6_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    },
    {
     "name": "x7",
     "layers": [
      {
       "src": "scene:captail_x7_p"
      }
     ],
     "caption": "12345",
     "layout": "guidance"
    }
   ]
  },
  {
   "id": "box_trip",
   "name": "box_trip: TRIP",
   "mode": "box",
   "lines": [
    {
     "text": "TRIP"
    },
    {
     "text": "{cons_avg:row}"
    },
    {
     "text": "{range_calc:row}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:gauge"
     }
    ]
   },
   "options": {
    "header": "picture"
   }
  },
  {
   "id": "box_drive",
   "name": "box_drive: DRIVE",
   "mode": "box",
   "lines": [
    {
     "text": "DRIVE"
    },
    {
     "text": "{speed:row}"
    },
    {
     "text": "{rpm:row}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:gauge"
     }
    ]
   },
   "options": {
    "header": "picture"
   }
  },
  {
   "id": "music",
   "name": "music: 8 символів + сцена",
   "mode": "text",
   "lines": [
    {
     "text": "{media.title}",
     "anim": "left",
     "stepMs": 700
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "scene:spectrum"
     }
    ],
    "caption": ""
   },
   "options": {
    "icons": [],
    "source": "none",
    "format": 96
   }
  },
  {
   "id": "car",
   "name": "car: 3 сигнали на все скло",
   "mode": "full",
   "lines": [
    {
     "text": "{eng_temp:row}"
    },
    {
     "text": "{batt_v:row}"
    },
    {
     "text": "{fuel_level:row}"
    }
   ]
  },
  {
   "id": "caricon",
   "name": "caricon: сигнали з іконкою",
   "mode": "info",
   "lines": [
    {
     "text": "{eng_temp:row}"
    },
    {
     "text": "{out_temp:row}"
    },
    {
     "text": "{batt_v:row}"
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "icon:thermometer"
     }
    ],
    "caption": "{clock}"
   },
   "options": {
    "selected": 0
   }
  },
  {
   "id": "oem_guidance",
   "name": "OEM навігація (довідка)",
   "mode": "street",
   "lines": [
    {
     "text": "REPUBLIQUE PLACE DE LA"
    },
    {
     "text": ""
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "bmp:arrow"
     }
    ],
    "layout": "guidance"
   },
   "options": {
    "prefix": ">"
   }
  },
  {
   "id": "oem_offroad",
   "name": "OEM off road: 2 шари (довідка)",
   "mode": "street",
   "lines": [
    {
     "text": ""
    },
    {
     "text": ""
    }
   ],
   "picture": {
    "layers": [
     {
      "src": "oem:block:96"
     },
     {
      "src": "oem:block:100",
      "blend": "or"
     }
    ],
    "layout": "guidance"
   },
   "options": {
    "prefix": ""
   }
  }
 ]
}
)json"
