# Ist-Zustand timetables (Stand 21.12.2026)

Dokumentation des Ausgangszustands vor der Weiterentwicklung (PlanCraft-Projekt
„Timetables – Weiterentwicklung", WBS 1). Alle Angaben ohne Secrets — Passwörter
und interne Hosts sind nicht Teil des Repos.

## Spring-Boot-App (`timetables`)

- **Stack:** Spring Boot 4.1.1 / Java 25, Paket `eu.bilch.timetables`
- **Repo:** `github.com/heinerbilch/timetables` (public), lokaler Stand: Commit `0f37396`
  (Merge PR #18 „fahrten-eva"), 44 Commits
- **Abruf:** Scheduler (`TimetableService`) lädt alle 60 s die FCHG-Änderungsdaten
  aller hinterlegten Bahnhof-EVAs (13 Abfragen) über die DB Timetables API;
  globaler Rate-Limiter erzwingt 1 Request/s (`ApiRateLimiter`)
- **API-Endpunkte der DB-API:** `/station/{pattern}`, `/fchg/{eva}`, `/rchg/{eva}`,
  `/plan/{eva}/{date}/{hour}` (Spec: `Timetables-1.0.274`)
- **Mapping/Persistenz:** XML (JAXB) → JPA-Modell `zug` / `fahrten` / `bahnhof` (3NF),
  Flyway-Migrationen V1–V4 (`ddl-auto: validate`), Upsert über Zugnummer + Planzeiten,
  Verspätung wird zur Laufzeit berechnet (nicht gespeichert)
- **Startup:** `BahnhofSeeder` (EVA-Nummern aus Enum `bahnclient/Bahnhof`, nie löschen)
  + `BahnhofVerifikation` gegen die API (Warnungen, bricht nie ab)
- **Secrets:** `BAHN_CLIENT_ID` / `BAHN_CLIENT_SECRET` nur als Env-Variablen, nicht im Repo
- **Tests:** `TimetableServiceTest` (Mapping, Verspätungsberechnung — ohne DB),
  Kontext-Test benötigt erreichbares PostgreSQL
- **Doku:** `README.md` im Repo; Abgabe-Material unter `~/Documents/alfa/projektarbeit`

## DWH (`timetables-dwh`)

- **Repo:** `github.com/heinerbilch/timetables-dwh` (public, seit 21.12.2026 gepusht)
- **Instanzen:** OLTP und DWH sind getrennte PostgreSQL-Instanzen, angebunden per
  `postgres_fdw` (Server `oltp_server`, Rollen `etl_user` im DWH, `oltp_readonly`
  mit Least-Privilege-GRANTs auf der Quelle)
- **DDL:** `ddl/` — Sternschema mit `dim_datum` (Feiertag/Ferien), `dim_uhrzeit`,
  `dim_bahnhof` (`ist_top10`), `dim_zug` (SCD Typ 1 per Natural-Key-Upsert),
  `fact_fahrt` (Verspätungs-Maße, `ist_ausgefallen`); Staging-Schema `stg_timetables`
- **ETL:** Prozedur `dwh.etl_lauf(start, ende)` — parametrisierte Fenster, idempotent
  (DELETE-then-INSERT im Staging, Fact-Upsert), DQ-Gates (Abbruch bei >20 % fehlenden
  Ist-Zeiten, >5 % >10 Min zu früh), Abschlussprotokollierung
- **Nachweis:** End-to-End-Läufe 23.–25.09.2026: 1522 Staging-Zeilen, 918 Fact-Zeilen,
  125 Ausfälle (davon 113 planlose Fahrten), DQ-Quote 7,42 %
- **Datamart:** `dm_puenktlichkeit` (View `ml_features`, Rolle `role_dm_puenktlichkeit`)
- **ML:** `ml/fact_prognose` (Tabelle vorhanden, noch leer)
- **Leer:** `adhoc/`, `monitoring/`

## Bekannte offene Punkte (→ PlanCraft-WBS)

| Punkt | WBS |
|---|---|
| Ist-Zeiten im Fact-Upsert (`ON CONFLICT DO UPDATE`) | 3.1 |
| Überlappende 70-Minuten-Fenster + Staging-DELETE auf `interval_end` | 3.2 |
| Idempotenz-Nachweis (doppelter `etl_lauf`-CALL → 0 neue Fact-Zeilen) | 3.3 |
| FK `fact_fahrt → dim_datum` physisch anlegen | 3.4 |
| Scheduling: pg_cron entfällt — Spring Batch + Quartz mit persistentem JobStore (beschlossen 21.12.) | 2.3 |
| DQ: 12 von 125 Ausfällen kategorisieren, Quote dokumentieren | 4.1 |
| Monitoring/Alerting für ETL-Läufe (`monitoring/`) | 4.2 |
| Cleanup vor Publikation (Passwörter, LAN-IP, projektarbeit-Ordner) | 2.1 |
| ETL publizieren (Repo `timetables-dwh` — 21.12. erledigt, Doku folgt) | 2.2 |
| Kafka-Stream (Key Zugnummer+Fahrtdatum, Consumer Groups, Replay) | 2.4 |
| Scaleway: eine Compute-Instanz für alles außer PostgreSQL (PG separat), Docker nur als Deploy-Vehikel | 2.5 / 2.6 |

## Entscheidungen vom 21.12.2026

- **Repo-Aufteilung:** App bleibt in `timetables`, DWH-SQL im eigenen Repo `timetables-dwh`
- **Hosting:** Ausnahme GitHub (Bewerbungs-Portfolio); Umzug nach Codeberg erst nach 3 Absagen
- **Deployment:** Scaleway, eine Compute-Instanz für App + Kafka, PostgreSQL separat;
  lokal kein Docker (App direkt via `./gradlew bootRun`)
