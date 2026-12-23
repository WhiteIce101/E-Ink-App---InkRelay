# InkRelay system diagrams

## Image preparation

```mermaid
flowchart LR
    Photo["Selected photo"] --> Editor["Image editor and preview"]
    Text["Text overlay"] --> Editor
    Editor --> Bitmap["264 × 176 monochrome bitmap"]
    Bitmap --> Pixels["Packed 1-bit pixels"]
```

## NFC image transfer

```mermaid
sequenceDiagram
    participant App as InkRelay
    participant Tag as SIC4310
    participant MCU as STM8
    participant Display as E Ink
    App->>Tag: Check power and UART status
    App->>Tag: Wake STM8
    loop 97 image packets
        App->>Tag: Send image packet via NFC-A
        Tag->>MCU: Forward packet over UART
        MCU->>Display: Process image data
        MCU-->>Tag: Packet ACK
        Tag-->>App: Return STM8 ACK
    end
    Note over App,Tag: Hold NFC session for up to 30 seconds
```

InkRelay scans while in the foreground. The user starts a transfer or EEPROM
operation explicitly. After the last ACK, the NFC session stays open until
the timer expires or the user ends it.

## EEPROM and diagnostics

```mermaid
flowchart TB
    Tag["SIC4310 over NFC-A"]
    Tag -->|"EEPROM pages"| Memory["Page viewer and summary writer"]
    Tag -->|"Power_Status register"| Samples["Timestamped readiness samples"]
    Samples --> Plot["SCAP, XVDD and UART plot"]
    Transfer["Packet replies and STM8 ACKs"] --> Debug["In-app debug log and Logcat"]
    Transfer --> Progress["Transfer progress and result"]
```
