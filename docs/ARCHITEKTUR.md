# Architektur timetables — Ingestion bis BI

Stand 22.12.2026. Ergänzt `docs/IST-ZUSTAND.md` (Ausgangszustand, WBS 1).
Alle Angaben ohne Secrets — Passwörter, interne Hosts und LAN-IPs sind nicht Teil des Repos.

## Komponenten und Datenfluss

```
DB Timetables API (FCHG / RCHG / PLAN)
        │  HTTPS, globaler Rate-Limiter 1 req/s (ApiRateLimiter)
        ▼
┌────────────────────────┐      ┌───────────────────────────────┐
│ Spring-Boot-App        │─────▶│ OLTP PostgreSQL (3NF)         │
│ github.com/heinerbilch/│      │ zug / fahrten / bahnhof       │
│ timetables             │      │ Flyway V1–V4, Upsert über     │
│ Scheduler: alle 60 s   │      │ Zugnummer + Planzeiten        │
└────────────────────────┘      └───────────────┬───────────────┘
                                                │ postgres_fdw
                                                │ Server oltp_server,
                                                │ etl_user (DWH) ← oltp_readonly (OLTP, least privilege)
                                                ▼
┌────────────────────────────────────────────────────────────────┐
│ DWH PostgreSQL (separate Instanz)                              │
│ github.com/heinerbilch/timetables-dwh                          │
│                                                                │
│  stg_timetables.stg_fahrten   Staging, DELETE-then-INSERT      │
│  dwh.etl_lauf(start, ende)    idempotenter Fact-Upsert,       │
│                               DQ-Gates + Abschlussprotokoll   │
│  Sternschema: fact_fahrt + dim_datum / dim_uhrzeit /          │
│               dim_bahnhof / dim_zug (SCD Typ 1)               │
└───────────────┬────────────────────────────────┬───────────────┘
                ▼                                ▼
   dm_puenktlichkeit.ml_features        ml/fact_prognose
   (View, Rolle role_dm_puenktlichkeit)  (Prognose-Tabelle)
                │                                │
                └──────────▶ BI / Demo-Abfrage ◄─┘
```

## Repos

| Repo | Inhalt |
|---|---|
| `github.com/heinerbilch/timetables` | Spring-Boot-App, Doku (`README.md`, `docs/`) |
| `github.com/heinerbilch/timetables-dwh` | DWH-SQL: `ddl/` (FDW-Setup, OLTP-Readonly-Rolle, Sternschema), `procs/etl_lauf.sql`, `datamart/`, `ml/`, `monitoring/`, `demo/` |

## Datenfluss im Detail

1. **Ingestion:** `TimetableService` lädt alle 60 s die FCHG-Änderungsdaten aller
   hinterlegten Bahnhof-EVAs (13 Abfragen) und mappt XML (JAXB) auf das JPA-Modell.
2. **OLTP:** Upsert in `zug` / `fahrten` / `bahnhof`; Verspätung wird zur Laufzeit
   berechnet, nicht gespeichert. Secrets nur als Env-Variablen (`BAHN_CLIENT_ID` /
   `BAHN_CLIENT_SECRET`).
3. **FDW-Brücke:** Auf der DWH-Instanz werden die OLTP-Tabellen als Foreign Tables
   im Schema `oltp_fdw` über den Server `oltp_server` angebunden. Die Quelle
   erlaubt nur die Rolle `oltp_readonly` mit Least-Privilege-GRANTs.
4. **ETL:** Prozedur `dwh.etl_lauf(p_start, p_ende)` — parametrisierte Fenster,
   Staging per DELETE-then-INSERT, Fact-Upsert (idempotent). DQ-Gates: Abbruch bei
   >20 % fehlenden Ist-Zeiten bzw. >5 % Abfahrten >10 Min zu früh. Abschluss mit
   Protokollierung der Lauf-Bilanz.
5. **Datamart / ML:** View `dm_puenktlichkeit.ml_features` (Label `verspaetung_abfahrt_min`)
   speist `ml/fact_prognose` (Prognosemodell Verspätung).
6. **BI:** Demo-Abfragen gegen das Sternschema bzw. den Datamart
   (siehe `demo/` im DWH-Repo).

## Qualität

- **Idempotenz:** Doppelter `etl_lauf`-CALL auf dasselbe Fenster liefert 0 neue Fact-Zeilen.
- **Nachweis** End-to-End 23.–25.09.2026: 1522 Staging-Zeilen, 918 Fact-Zeilen,
  125 Ausfälle (davon 113 planlose Fahrten), DQ-Quote 7,42 %.

## Betrieb (geplant, WBS 2)

- **Orchestrierung:** Spring Batch + Quartz mit persistentem JobStore in PostgreSQL
  (JVM-only; pg_cron entfällt). Airflow nur als Design-Skizze im README.
- **Streaming:** Kafka-Stream der Fahrt-Events, Key = Zugnummer + Fahrtdatum,
  Consumer Groups, Offsets/Replay.
- **Deployment:** Scaleway — eine Compute-Instanz für App + Kafka, PostgreSQL separat;
  docker-compose nur als Deploy-Vehikel.
