# Distributed E-Commerce Inventory & Order System

A Java implementation of a distributed e-commerce inventory and order
system. Product inventory is distributed across three warehouse locations
(**Kampala**, **Nairobi**, **Dar es Salaam**). Placing an order requires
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
          +--------------+--+   +-----+-----------+   +-----------------+
          |  WH-KLA Kampala |   |  WH-NBO Nairobi |   | WH-DAR Dar es   |
          |  fragment:      |   |  fragment:      |   | Salaam fragment:|
          |  Laptop x5      |   |  Laptop x3      |   |  Smartphone x4  |
          |  Smartphone x12 |   |  Smartphone x6  |   |  Keyboard x15   |
          |  Headphones x20 |   |  Headphones x10 |   |  Monitor x2     |
          |  Keyboard x8    |   |  Monitor x7     |   |  Mouse x25      |
          +-----------------+   +-----------------+   +-----------------+
```

Allocation prefers the fragment with the most stock, so an order touches
as few sites as possible; when no single warehouse can fulfil a line, it
is split across warehouses (e.g. 6 laptops = 5 from Kampala + 1 from
Nairobi) and all of them join the same 2PC transaction.

## How to run

Requires JDK 17+ (`javac -version`).

```bash
./run-demo.sh     # scripted demo: catalogue -> cross-warehouse order
                  # -> receipt -> oversell attempt that changes nothing
./test.sh         # integration tests (commit, abort, insufficient stock)
```

On Windows use `run-demo.bat` / `test.bat` / `build.bat` instead
(if `./run-demo.sh` says permission denied on Linux/macOS, run
`chmod +x *.sh` once, or `bash run-demo.sh`).

Interactive mode (starts the three nodes on ports 9101-9103, then a menu).
Add `--in-process` to run the nodes inside the same JVM instead of over
sockets (e.g. `Main --demo --in-process`) — same distributed query and
2PC logic, useful where socket connections are restricted:

```bash
./build.sh
java -cp out com.kylo.ecommerce.app.Main
```

### Run each warehouse as its own process

```bash
./build.sh
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-KLA 9101   # terminal 1
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-NBO 9102   # terminal 2
java -cp out com.kylo.ecommerce.node.WarehouseNodeServer WH-DAR 9103   # terminal 3
java -cp out com.kylo.ecommerce.app.Main --nodes localhost:9101,localhost:9102,localhost:9103
```

Receipts are printed and also saved to `receipts/<order-id>.txt`.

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
Laptop (P100)                x6     $5394.00
    fulfilled from WH-KLA       x5
    fulfilled from WH-NBO       x1
Keyboard (P103)              x10     $450.00
    fulfilled from WH-DAR       x10
--------------------------------------------------
TOTAL                              $5844.00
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
src/test/java/com/kylo/ecommerce/
  SystemTest    dependency-free integration tests over real sockets
build.sh / run-demo.sh / test.sh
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
