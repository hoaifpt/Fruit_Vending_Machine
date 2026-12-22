# FreshVend 3D machine model (FreeCAD)

3D layout model of the assembled FreshVend machine, with an interactive simulation of one dispense cycle.

| File | Purpose |
|---|---|
| `FreshVend_May_hoan_chinh.FCStd` | The model (open in FreeCAD 1.x). |
| `FreshVend_May_hoan_chinh.FCMacro` | Rebuilds the whole model from a parts list and opens the control panel (doors, fans, trays, dispense cycle). Macro > Execute macro. |
| `FreshVend_Mo_phong_xuat_hang.FCMacro` | Opens only the dispense simulation panel on a model that is already open. |

## What is modelled

- Aluminium profile frame 30 mm: width 800 mm, depth 630 mm, height 900 mm; dispensing mechanism 300 mm above the ground (given by the hardware owner).
- Insulated shell of 50 mm sandwich panels (0.3 mm steel on both faces, EPS core), two acrylic doors with handles.
- Cooling unit: aluminium evaporator behind the two 12 cm fans, condenser coil on the water can with its 220 V fan, compressor, throttling valve, pipes.
- Two FIFO columns (A, B): rotating tray with ring gear, lower and upper gate driven by MG996R servos (continuous rotation, time-controlled), V-153-1C25 lever micro-switch that confirms the drop.
- Electronics bay: 12 V 40 A supply, FV-CTRL Rev-S3 board, two XL4015 modules.
- Payment column on the right side: partition wall, acrylic sheet and the payment screen in the middle.

## Dispense simulation (firmware 0.4.0, `app_config.h`)

OPENING_LOWER 600 ms, HOLD_LOWER 700 ms (bowl falls, one pulse on the drop switch), CLOSING_LOWER 700 ms, OPENING_UPPER 600 ms, HOLD_UPPER 700 ms (stack drops one step), CLOSING_UPPER 700 ms: about 4.0 s. The two gates are never open at the same time.

## Accuracy

Only the frame size, profile, panel build-up and mechanism height are measured values. Positions and sizes of the parts inside, the width of the payment column and the size of the screen are estimates from photos; check them on the machine before using the model for fabrication.
