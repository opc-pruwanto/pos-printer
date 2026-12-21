# mpos-printer-receipt

![version](https://img.shields.io/badge/version-1.1.0-blue)

MPOS Printer Implementation using Java Point of Sales Using escpos-coffee Library

## Features (v1.1.0)
- Swing GUI for cross-platform use
- Start/Stop WebSocket server from GUI
- Real-time log display in GUI (monospace, auto-scroll)
- Printer selection from system dropdown
- Edit and save printer configuration (port, printer, font family, font size) via GUI
- Font family and size selection via dropdown (only valid values)
- Configuration changes require manual server restart
- WebSocket server for receiving print jobs
- Supports print jobs in JSON and delimited string format
- Receipt printing: text and barcode (image printing not yet implemented)
- Label printing (protocol v1, PPLA) for the Argox OS-214NU, two labels per row
- Document printing (protocol v1, `type: "document"`) for 80 mm ESC/POS receipts, table bills, and station tickets, including the monitor's `COPY / REPRINT` mark; document output never opens the cash drawer
- "Print calibration" button in the GUI
- Label and document printing are off unless their profiles (and shared `label.token`) are set in `printer.properties`; legacy receipt printing is unchanged and does not require a token
- Logging and error handling
- Example WebSocket client provided

## Overview
This application acts as a WebSocket server that receives receipt, label, and document print jobs: receipts and protocol v1 documents print on an ESC/POS-compatible 80 mm printer, and labels use PPLA (Argox OS-214NU). It is designed for easy integration with POS systems or any application that needs to print receipts remotely.

## How to Run

### Swing GUI (Recommended)

> **Requirements:**
> - Java 17 or higher to run the JAR (JavaFX 21 requires Java 17+)
> - JDK 21 to build or run through Maven (enforced by `maven-enforcer-plugin`)
> - Maven 3.6+

To launch the graphical user interface (GUI):

```sh
mvn clean compile exec:java
```

This will start the Swing-based GUI, where you can:
- Start/Stop the WebSocket server
- View real-time logs
- Edit printer configuration via the menu

If you change the configuration, you must manually stop and restart the server for changes to take effect.

### Command-Line (Legacy)

You can still run the server without the GUI:

```sh
mvn exec:java -Dexec.mainClass="id.modefashion.printer.App"
```

or

```sh
mvn clean compile exec:java -Dexec.mainClass="id.modefashion.printer.App"
```

## Running with a Script

You can create a simple script to run the application JAR on your platform:

### Linux (Bash)
Create a file named `run-printer.sh`:
```bash
#!/bin/bash
java -jar printer-1.1.0-jar-with-dependencies.jar
```
Make it executable:
```sh
chmod +x run-printer.sh
```
Run it:
```sh
./run-printer.sh
```

### Windows (Batch)
Create a file named `run-printer.bat`:
```bat
@echo off
java -jar printer-1.1.0-jar-with-dependencies.jar
pause
```
Double-click the batch file to run the application.

## Configuration
Edit the `printer.properties` file to set your printer name, port, font family, and font size:

```
printer.port = 20001
printer.name = BP-LITE 80D+80X Printer
font.family = Font_A_Default
font.size = _1
```

Label printing is turned on by setting the `label.*` keys in `printer.properties` (`label.printers`, `label.token`, `label.<id>.queue` and the rest); see the commented sample in `printer.properties`.

Document printing (protocol v1) is turned on by setting `document.printers` and `document.<id>.queue`; it uses the same `label.token` as protocol v1 label jobs:

```
label.token = CHANGE_ME
document.printers = receipt-printer
document.receipt-printer.queue = BP-LITE 80D+80X Printer
# optional
document.max.lines = 500
document.receipt-printer.queue.capacity = 20
```

`document.<id>.queue` is an OS print queue name just like `label.<id>.queue`. Leave `document.printers` unset to disable document jobs completely; existing label-only installations do not need to change anything.

## Usage Scenario

1. **Start the Server**
   - Run the application as described above. The server will listen for WebSocket connections on the port specified in `printer.properties` (default: 20001).

2. **Send a Print Job**
   - Connect to the server using a WebSocket client (from your POS system, a test tool, or a custom script).
   - Send a message containing the receipt data. The server supports two formats:
     - **Structured JSON** (recommended):
       ```json
       [
         { "type": "string", "content": "Item 1   $10.00" },
         { "type": "string", "content": "Item 2   $5.00" },
         { "type": "barcode", "content": "1234567890" }
       ]
       ```
     - **Delimited String** (legacy/simple):
       ```
       Item 1   $10.00#Item 2   $5.00#Thank you!
       ```
       (Each line separated by `#`)

3. **Receipt Printing**
   - The server will process the message and print the receipt using the configured printer.
   - Supported line types: `string` (text), `barcode` (barcode). Image printing is not yet implemented.

4. **Response**
   - The server will send a "Success" message back to the client after processing the legacy print job.

### Protocol v1 document jobs (80 mm ESC/POS)

Protocol v1 clients (such as `pos-restaurant-monitor` controlled receipt reprints) send a JSON object with `"v": 1` and `"type": "document"`. The agent validates the job, renders the supplied lines to ESC/POS for an 80 mm printer, prints them in FIFO order on the configured `printer` profile, and replies once with a protocol v1 `ok` or `error` JSON frame. The monitor adds the `COPY / REPRINT` lines to the document; the agent prints all lines verbatim (including leading/trailing spaces) and never reflows, edits, or adds receipt data.

```json
{
  "v": 1,
  "type": "document",
  "jobId": "8f5e2b1a-7f0e-4c2e-9e0a-2a7d2e1f9b10",
  "printer": "receipt-printer",
  "token": "CHANGE_ME",
  "document": {
    "kind": "receipt",
    "width": 42,
    "lines": [
      { "text": "      *** COPY / REPRINT ***", "style": "large" },
      { "text": "Dicetak: 2026-12-21 14:32 WIB", "style": "normal" },
      { "text": "Total                            25.000", "style": "normal" }
    ],
    "copies": 1
  }
}
```

- `document.kind`: `receipt`, `bill`, or `ticket`.
- `document.width`: integer 20..80 (the monitor uses 42 columns for 80 mm).
- `document.lines`: 1..`document.max.lines` entries; each `text` is a string up to 500 chars with no control characters (ESC/POS injection and embedded newlines are rejected), and optional `style` is `normal`, `bold`, or `large` (`bold` = emphasized; `large` = emphasized + double-height so the 42-column banner does not wrap).
- `document.copies`: optional integer 1..5 (default 1); each copy is cut separately.
- Authentication uses the shared `label.token`; an empty token, wrong token, unknown `printer`, or invalid payload returns a protocol v1 `error` with `UNAUTHORIZED`, `UNKNOWN_PRINTER`, or `BAD_REQUEST`.
- Success reply: `{"v":1,"jobId":"...","status":"ok","rows":N,"labels":0,"ms":M}` (same schema as label replies; `rows` = printed text rows including copies).
- Failure replies use `{"v":1,"jobId":"...","status":"error","code":"...","message":"..."}` with `BAD_REQUEST`, `UNAUTHORIZED`, `UNKNOWN_PRINTER`, `PRINTER_UNAVAILABLE` (transient spooler errors retried twice), `PRINT_FAILED` (deterministic write failure), `QUEUE_FULL`, or `INTERNAL`. The agent replies exactly once per accepted job; if no reply arrives within the client's timeout (30 s in the monitor), the client reports `TIMEOUT`.
- Prints are cut with a 4-line feed and never emit a cash-drawer kick (`ESC p`) sequence.

## Example WebSocket Client (Python)

```python
import websocket
import json

ws = websocket.create_connection("ws://localhost:20001")
receipt = [
    {"type": "string", "content": "Item 1   $10.00"},
    {"type": "string", "content": "Item 2   $5.00"},
    {"type": "barcode", "content": "1234567890"}
]
ws.send(json.dumps(receipt))
print(ws.recv())  # Should print 'Success'
ws.close()
```

## Notes
- Make sure your printer is connected and matches the name in `printer.properties`.
- Receipt and document printing require an ESC/POS-compatible printer; label printing supports PPLA printers such as the Argox OS-214NU.
- Document jobs are sent as one pre-rendered ESC/POS stream per copy and share the label token; keep `label.token` secret and configure the same value as `PRINTER_TOKEN` in the monitor.
- For advanced integration, refer to the code and memory-bank documentation.
