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
        MV[main_vipd]
        MS[main_oprtv_ctrl]
        MB[main_bzip3]
        MD[dpva_control]
    end

    subgraph Business Logic Layer
        VIPD[vipd.c]
        SPW[my_spw.c]
        DPVA[dpva_parser.c]
        BZ3[bzip3.h]
    end

    subgraph Driver Layer
        UART[my_uart.c]
        SPW_D[spw1906]
        MKIO[dpva_mkio]
    end

    subgraph RTOS Layer
        OS[ic1906 Kernel]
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
    SPW --> SPW_D
    DPVA --> MKIO

    UART --> OS
    SPW --> OS
    
    classDef default fill:#f9f9f9,stroke:#333,stroke-width:1px;
    classDef app fill:#d4e157,stroke:#333;
    classDef logic fill:#4fc3f7,stroke:#333;
    classDef driver fill:#ffb74d,stroke:#333;
    classDef os fill:#e57373,stroke:#333;

    class Main,MV,MS,MB,MD app;
    class VIPD,SPW,DPVA,BZ3 logic;
    class UART,SPW_D,MKIO driver;
    class OS os;
```
