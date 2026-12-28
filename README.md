# Distributed E-Commerce Inventory & Order System

A Java implementation of a distributed e-commerce inventory and order
system. Product inventory is distributed across three warehouse locations
(**Addis Ababa**, **Dire Dawa**, **Hawassa** — all in Ethiopia). Prices are in **ETB (Ethiopian birr)**. Placing an order requires
checking stock across the different nodes, updating inventory as one
distributed transaction, and generating a customer receipt.

## DDBMS concepts covered

| Concept | Where it is implemented |
|---|---|
| **Horizontal Fragmentation (Ch. 3)** | The global relation `INVENTORY(product_id, warehouse_id, quantity)` is fragmented by `warehouse_id`. Each warehouse node stores only its own fragment (`node/SeedData.java`, `node/WarehouseNode.java`). Fragments are disjoint and their union is the global relation. |
| **Distributed Query Processing (Ch. 4)** | A stock/catalogue query is decomposed into one sub-query per fragment, sent to all nodes **in parallel** (scatter), and the partial answers are merged (gather) — a distributed `GROUP BY product_id` with `SUM(quantity)` (`coordinator/OrderCoordinator.java#listCatalog`). |
| **Distributed Transactions & 2-Phase Commit (Ch. 6)** | The coordinator runs 2PC with the involved warehouses as participants: **Phase 1** `PREPARE` — each node checks its fragment, reserves the units and votes YES/NO. **Phase 2** — all YES ⇒ `COMMIT` everywhere and a receipt is issued; any NO or unreachable node ⇒ `ABORT` everywhere, releasing all reservations. The order is atomic across sites: it happens at every warehouse or at none. |

Networking is plain TCP sockets with a small pipe-separated protocol
(`PING`, `LIST`, `QUERY`, `PREPARE`, `COMMIT`, `ABORT`), so each
warehouse can run as its own process or on its own machine. There are
**no external dependencies** — only a JDK 17 or newer.

## Architecture

```
                    +----------------------+
                    |   OrderCoordinator   |   distributed query (scatter-gather)
                    |      (app/Main)      |   allocation + 2PC coordinator
                    +----+------------+----+
              PREPARE/   |            |   PREPARE/
              COMMIT     |            |   COMMIT
          +-------------------+  +-------------------+  +-------------------+
          | WH-ADD            |  | WH-DIR            |  | WH-HAW            |
          | Addis Ababa       |  | Dire Dawa         |  | Hawassa           |
          | fragment:         |  | fragment:         |  | fragment:         |
          |  Laptop x5        |  |  Laptop x3        |  |  Smartphone x4    |
          |  Smartphone x12   |  |  Smartphone x6    |  |  Keyboard x15     |
          |  Headphones x20   |  |  Headphones x10   |  |  Monitor x2       |
          |  Keyboard x8      |  |  Monitor x7       |  |  Mouse x25        |
          +-------------------+  +-------------------+  +-------------------+
```

Allocation prefers the fragment with the most stock, so an order touches
as few sites as possible; when no single warehouse can fulfil a line, it
is split across warehouses (e.g. 6 laptops = 5 from Addis Ababa + 1 from
Dire Dawa) and all of them join the same 2PC transaction.

## How to run the project

### Prerequisites

- **JDK 17 or newer** (no other dependencies — no Maven/Gradle needed).
  Check your version:

  ```bash
  javac -version    # should print 17 or higher, e.g. javac 21.0.1
  ```

  If `javac` is not recognized, install a JDK (e.g. Eclipse Temurin 21
  from https://adoptium.net) and make sure its `bin` folder is on your
  `PATH`, then open a new terminal and check again.
- **Git**, to clone the repository (or download the ZIP from GitHub and
  extract it).

### Step 1 — Get the code

```bash
git clone https://github.com/kylo-dere/Distributed-E-Commerce-Inventory-Order-System-.git
cd Distributed-E-Commerce-Inventory-Order-System-
```

### Step 2 — Run the web UI (recommended)

Start the web server, then open **http://localhost:8080** in your browser:

**Windows (PowerShell or CMD):**

```powershell
.\run-web.bat
```

**Linux / macOS:**

```bash
bash run-web.sh
```

The page shows the three warehouse nodes (Addis Ababa, Dire Dawa,
Hawassa) with their stock levels, the global catalogue as product
cards with ETB prices and per-warehouse stock (searchable), and a live
cart: use the + / − steppers, enter a customer name, click
**Place order (2PC)**, and the receipt appears on the page showing
which warehouse fulfilled each item (with a Print receipt button).
Stock on the page refreshes after every order. Stop the server with `Ctrl+C`. (Use
`run-web.bat --port 9090` / `bash run-web.sh --port 9090` if port 8080
is busy, then open that port instead.)

#### Check each server

There are 4 servers: the web UI on port **8080** and one warehouse
server per city — Addis Ababa **9101**, Dire Dawa **9102**,
Hawassa **9103**.

1. **Web page** — each warehouse card at <http://localhost:8080>
   shows a green **Online** (or red **Offline**) status with its
   address and ping time. Click **↻ Refresh stock** to re-check.
2. **Health URL** — open <http://localhost:8080/api/health> to ping
   every warehouse server and see `online`/`offline` for each:
   `[{"id":"WH-ADD","location":"Addis Ababa","endpoint":"localhost:9101","status":"online","responseMs":2}, ...]`
3. **PowerShell port check** — `TcpTestSucceeded : True` means that
   server is listening:

   ```powershell
   Test-NetConnection localhost -Port 8080
   Test-NetConnection localhost -Port 9101
   Test-NetConnection localhost -Port 9102
   Test-NetConnection localhost -Port 9103
   ```

4. **Ping a warehouse server directly** (PowerShell; warehouse
   servers do not speak HTTP):

   ```powershell
   function Test-Warehouse($port) {
     $c = New-Object Net.Sockets.TcpClient('localhost', $port)
     $s = $c.GetStream()
     $w = New-Object IO.StreamWriter($s); $w.AutoFlush = $true
     $r = New-Object IO.StreamReader($s)
     $w.WriteLine('PING'); $r.ReadLine(); $c.Close()
   }
   Test-Warehouse 9101   # OK|WH-ADD|Addis Ababa
   Test-Warehouse 9102   # OK|WH-DIR|Dire Dawa
   Test-Warehouse 9103   # OK|WH-HAW|Hawassa
   ```

### Step 3 — Run the console demo

The demo starts the three warehouse nodes (Addis Ababa, Dire Dawa,
Hawassa) on ports 9101–9103, prints the global catalogue
(distributed query), places an order that spans warehouses using
2-Phase Commit, prints the receipt, then tries an oversell order that
is rejected without changing stock.

**Windows (PowerShell or CMD):**

```powershell
.\run-demo.bat
```

**Linux / macOS:**

```bash
bash run-demo.sh
```

You should see output ending with the catalogue after the order
(laptops drop from 8 to 2) and `Order correctly rejected: only 22
unit(s) of P101 available...`. The receipt is also saved to
`receipts/<order-id>.txt`.

### Step 4 — Run it interactively in the console (place your own orders)

Build once, then start the app. It starts the three warehouse nodes
itself and shows a menu:

**Windows:**

```powershell
.\build.bat
java -cp out com.kylo.ecommerce.app.Main
```

**Linux / macOS:**

```bash
bash build.sh
java -cp out com.kylo.ecommerce.app.Main
```

Then use the menu:

```
1. View global catalogue (distributed query)
2. Place an order (2-Phase Commit)
0. Exit
```

Choose `2`, enter a customer name, then enter product IDs and
quantities one at a time (press Enter on a blank product ID to finish).
Product IDs: `P100` Laptop, `P101` Smartphone, `P102` Headphones,
`P103` Keyboard, `P104` Monitor, `P105` Mouse. For example, ordering
`P100` x6 splits the order across Addis Ababa (5) and Dire Dawa (1) and
prints a receipt showing both warehouses.

> If socket connections are restricted on your machine, add
> `--in-process` to run the nodes inside the same JVM instead — same
> distributed query and 2PC logic:
> `java -cp out com.kylo.ecommerce.app.Main --demo --in-process`

### Step 5 — Run the tests

**Windows:** `.\test.bat` &nbsp;|&nbsp; **Linux / macOS:** `bash test.sh`

Expected result: `ALL TESTS PASSED (14 checks)` — covering the merged
catalogue, a cross-warehouse committed order, an oversell that changes
nothing, a NO vote, and an abort releasing reserved stock.

### Optional — Run each warehouse as its own process

This shows the truly distributed setup: three separate node processes
plus the coordinator connecting to them over sockets. Build first
(`.\build.bat` / `bash build.sh`), then:

```bash
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-ADD 9101   # terminal 1
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-DIR 9102   # terminal 2
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-HAW 9103   # terminal 3
java -cp out com.kylo.ecommerce.app.Main --nodes localhost:9101,localhost:9102,localhost:9103   # terminal 4
```

Stop each node with `Ctrl+C` when you are done.

### Troubleshooting

- **`javac` / `java` not recognized** — JDK not installed or not on
  `PATH` (see Prerequisites); open a new terminal after installing.
- **`Address already in use` / port 9101 busy** — another copy of the
  app or node is still running; close it, or wait a few seconds and
  retry.
- **`permission denied` running a `.sh` script (Linux/macOS)** — run it
  with `bash run-demo.sh`, or `chmod +x *.sh` once.
- **Receipts** are printed on screen and saved to
  `receipts/<order-id>.txt` in the project folder.

## Example receipt

```
==================================================
        DISTRIBUTED E-COMMERCE RECEIPT
==================================================
Order ID       : ORD-1A2B3C4D
Transaction ID : TX-5E6F7A8B
Customer       : Abdi
Status         : COMMITTED (2-Phase Commit)
--------------------------------------------------
Laptop (P100)              x6     ETB 870,000.00
    fulfilled from WH-ADD       x5
    fulfilled from WH-DIR       x1
Keyboard (P103)            x10     ETB 45,000.00
    fulfilled from WH-HAW       x10
--------------------------------------------------
TOTAL                              ETB 915,000.00
==================================================
```

## Project structure

```
src/main/java/com/kylo/ecommerce/
  model/        Product, OrderItem, StockSnapshot, Allocation, Receipt, Money
  node/         SeedData (fragments), WarehouseNode (2PC participant),
                WarehouseNodeServer (socket server, runnable per warehouse)
  coordinator/  WarehouseTransport, NodeClient (socket stub),
                InProcessNodeClient, OrderCoordinator (distributed query,
                allocation, 2PC), InsufficientStock/OrderAborted exceptions
  app/          Main (interactive menu / --demo / --nodes)
  web/          WebApp (built-in HTTP server + JSON API for the web UI)
src/main/resources/web/index.html   the web UI page
src/test/java/com/kylo/ecommerce/
  SystemTest    dependency-free integration tests (in-process transport)
build.sh / run-demo.sh / test.sh   (and .bat equivalents for Windows)
```

## Design notes & limits

- **Reservations:** units reserved by a prepared transaction are invisible
  to other transactions, so concurrent orders cannot promise the same unit.
- **Idempotency:** repeated `PREPARE`/`COMMIT`/`ABORT` for the same
  transaction id are safe, which makes coordinator retries harmless.
- **Failure handling:** a NO vote or an unreachable node during PREPARE
  aborts the whole transaction. Once the COMMIT decision is made it is
  final and retried; a production system would persist that decision in a
  coordinator log for recovery (noted in `OrderCoordinator`).
- **Scope:** inventory is held in memory per node (seeded from
  `SeedData`); swapping in a per-node database file is the natural next
  step and does not change the protocol or the 2PC logic.
