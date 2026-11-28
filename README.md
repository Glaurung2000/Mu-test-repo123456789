# Mu-test-repo12345678910
This is test repository
Hello world!
:)
Test WI-FI connection attempt № 01
Test WI-FI connection attempt № 02
```mermaid
graph TD
    subgraph Application Layer
        Main[main.c]
        MV[main_vipd.c]
        MS[main_oprtv_ctrl.c]
        MD[dpva_control.c]
        MB[main_bzip3.c]
    end

    subgraph Main Logic Layer
        VIPD[vipd.c]
        UART[my_uart.c]
        SPW[my_spw.c]
        DPVA[dpva_parser.c]
        BZ3[bzip3.h]
    end

    subgraph Hardware Abstraction Layer / Drivers
        IC1906_UART[apbuart.h]
        IC1906_SPW[spw1906.h]
        IC1906_MKIO[dpva_mkio.h]
        IC1906_TIME[ic1906/timeout_q.h]
    end

    subgraph Hardware
        HW_UART((UART Controller))
        HW_SPW((SpaceWire Controller))
        HW_MKIO((MKIO Controller))
    end

    Main --> MV
    Main --> MS
    Main --> MB
    Main --> MD

    MV --> VIPD
    MS --> SPW
    MD --> DPVA
    MB --> BZ3

    VIPD --> UART
    UART --> IC1906_UART
    
    SPW --> IC1906_SPW
    SPW --> IC1906_TIME
    DPVA --> IC1906_MKIO

    IC1906_UART --> HW_UART
    IC1906_SPW --> HW_SPW
    IC1906_MKIO --> HW_MKIO

    classDef default fill:#f9f9f9,stroke:#333,stroke-width:1px;
    classDef app fill:#d4e157,stroke:#333;
    classDef logic fill:#4fc3f7,stroke:#333;
    classDef hal fill:#ffb74d,stroke:#333;
    classDef hw fill:#e0e0e0,stroke:#333,stroke-width:2px,stroke-dasharray: 5 5;

    class Main,MV,MS,MB,MD app;
    class VIPD,SPW,DPVA,BZ3,UART logic;
    class IC1906_UART,IC1906_SPW,IC1906_MKIO,IC1906_TIME hal;
    class HW_UART,HW_SPW,HW_MKIO hw;
```
