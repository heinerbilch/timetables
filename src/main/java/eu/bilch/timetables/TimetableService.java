package eu.bilch.timetables;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import eu.bilch.timetables.bahnclient.Arrival;
import eu.bilch.timetables.bahnclient.Departure;
import eu.bilch.timetables.bahnclient.Stop;
import eu.bilch.timetables.bahnclient.TrainLine;
import eu.bilch.timetables.model.BahnhofEntity;
import eu.bilch.timetables.model.Fahrt;
import eu.bilch.timetables.model.Zug;

@Service
public class TimetableService {

    private static final DateTimeFormatter ZEIT_FORMAT = DateTimeFormatter.ofPattern("yyMMddHHmm");

    private final BahnApiService bahnApiService;
    private final BahnhofRepository bahnhofRepository;
    private final FahrtRepository fahrtRepository;
    private final ZugRepository zugRepository;
    private final Logger logger = LoggerFactory.getLogger(TimetableService.class);

    public TimetableService(BahnApiService bahnApiService, BahnhofRepository bahnhofRepository,
            FahrtRepository fahrtRepository, ZugRepository zugRepository) {
        this.bahnApiService = bahnApiService;
        this.bahnhofRepository = bahnhofRepository;
        this.fahrtRepository = fahrtRepository;
        this.zugRepository = zugRepository;
    }

    @Scheduled(initialDelay = 3000, fixedDelay = 60000)
    public void aktualisiereFahrten() {
        for (BahnhofEntity bahnhof : bahnhofRepository.findAll()) {
            aktualisiereFahrtenFuerEva(bahnhof.getEvaNummer());
        }
    }

    void aktualisiereFahrtenFuerEva(String evaNummer) {
        try {
            List<Stop> stops = Optional.ofNullable(bahnApiService.fetchFchg(evaNummer))
                    .flatMap(timetable -> Optional.ofNullable(timetable.getStops()))
                    .orElse(List.of());
            Optional<BahnhofEntity> bahnhof = bahnhofRepository.findById(evaNummer);
            if (bahnhof.isEmpty()) {
                logger.warn("EVA {} ist nicht in der bahnhof-Tabelle hinterlegt", evaNummer);
                return;
            }
            for (Stop stop : stops) {
                toFahrt(stop).ifPresent(fahrt -> {
                    fahrt.setBahnhof(bahnhof.get());
                    speichereOderAktualisiere(fahrt);
                });
            }
        } catch (Exception e) {
            logger.warn("Fehler beim Aktualisieren der Fahrten für EVA {}: {}",
                    evaNummer, e.getLocalizedMessage());
        }
    }

    Optional<Fahrt> toFahrt(Stop stop) {
        Optional<Arrival> ankunft = erstesElement(stop.getArrivals());
        Optional<Departure> abfahrt = erstesElement(stop.getDepartures());
        if (ankunft.isEmpty() && abfahrt.isEmpty()) {
            return Optional.empty();
        }
        TrainLine trainLine = stop.getTrainLine();
        Optional<String> nummer = zugNummer(abfahrt, ankunft, trainLine);
        if (nummer.isEmpty()) {
            logger.trace("Stop ohne ermittelbare Zugnummer wird übersprungen: {}", stop.getId());
            return Optional.empty();
        }
        Zug zug = new Zug(nummer.get(), trainLine != null ? trainLine.getC() : null);
        return Optional.of(new Fahrt(zug,
                ankunft.flatMap(a -> ersteStation(a.getPpth())).orElse(null),
                abfahrt.flatMap(d -> letzteStation(d.getPpth())).orElse(null),
                abfahrt.flatMap(d -> parseZeit(d.getPt())).orElse(null),
                ankunft.flatMap(a -> parseZeit(a.getPt())).orElse(null),
                abfahrt.flatMap(d -> parseZeit(d.getCt())).orElse(null),
                ankunft.flatMap(a -> parseZeit(a.getCt())).orElse(null)));
    }

    private Optional<String> zugNummer(Optional<Departure> abfahrt, Optional<Arrival> ankunft,
            TrainLine trainLine) {
        return abfahrt.flatMap(d -> Optional.ofNullable(d.getL()))
                .or(() -> ankunft.flatMap(a -> Optional.ofNullable(a.getL())))
                .or(() -> zugNummerAusTrainLine(trainLine));
    }

    private Optional<String> zugNummerAusTrainLine(TrainLine trainLine) {
        if (trainLine == null || trainLine.getN() == null) {
            return Optional.empty();
        }
        String nummer = trainLine.getN();
        if (trainLine.getC() != null) {
            nummer = trainLine.getC() + " " + nummer;
        }
        return Optional.of(nummer);
    }

    public OptionalInt verspaetungMinuten(Fahrt fahrt) {
        if (fahrt == null) {
            return OptionalInt.empty();
        }
        OptionalInt abfahrt = verspaetung(fahrt.getAbfahrtszeitPlan(), fahrt.getAbfahrtszeitIst());
        if (abfahrt.isPresent()) {
            return abfahrt;
        }
        return verspaetung(fahrt.getAnkunftszeitPlan(), fahrt.getAnkunftszeitIst());
    }

    private OptionalInt verspaetung(LocalDateTime plan, LocalDateTime ist) {
        if (plan == null || ist == null) {
            return OptionalInt.empty();
        }
        return OptionalInt.of((int) Duration.between(plan, ist).toMinutes());
    }

    private void speichereOderAktualisiere(Fahrt fahrt) {
        Zug zug = speichereOderAktualisiereZug(fahrt.getZug());
        fahrt.setZug(zug);
        fahrtRepository.findByZugZugNummer(zug.getZugNummer()).stream()
                .filter(bestehende -> gleicheFahrt(bestehende, fahrt))
                .findFirst()
                .ifPresentOrElse(
                        bestehende -> aktualisiereBestehende(bestehende, fahrt),
                        () -> fahrtRepository.save(fahrt));
    }

    private boolean gleicheFahrt(Fahrt bestehende, Fahrt neu) {
        return Objects.equals(bestehende.getAbfahrtszeitPlan(), neu.getAbfahrtszeitPlan())
                && Objects.equals(bestehende.getAnkunftszeitPlan(), neu.getAnkunftszeitPlan());
    }

    private void aktualisiereBestehende(Fahrt bestehende, Fahrt neu) {
        if (bestehende.getBahnhof() == null) {
            bestehende.setBahnhof(neu.getBahnhof());
        }
        bestehende.setStartBahnhof(neu.getStartBahnhof());
        bestehende.setZielBahnhof(neu.getZielBahnhof());
        bestehende.setAbfahrtszeitIst(neu.getAbfahrtszeitIst());
        bestehende.setAnkunftszeitIst(neu.getAnkunftszeitIst());
        bestehende.setTimestamp(LocalDateTime.now());
        fahrtRepository.save(bestehende);
    }

    private Zug speichereOderAktualisiereZug(Zug zug) {
        return zugRepository.findById(zug.getZugNummer())
                .map(bestehender -> aktualisiereZugTyp(bestehender, zug))
                .orElseGet(() -> zugRepository.save(zug));
    }

    private Zug aktualisiereZugTyp(Zug bestehender, Zug neu) {
        if (neu.getZugTyp() != null && !neu.getZugTyp().equals(bestehender.getZugTyp())) {
            bestehender.setZugTyp(neu.getZugTyp());
            return zugRepository.save(bestehender);
        }
        return bestehender;
    }

    private Optional<LocalDateTime> parseZeit(String zeit) {
        if (zeit == null || zeit.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDateTime.parse(zeit, ZEIT_FORMAT));
        } catch (DateTimeParseException e) {
            logger.warn("Unparsebare Zeitangabe: {}", zeit);
            return Optional.empty();
        }
    }

    private Optional<String> ersteStation(String ppth) {
        return Optional.ofNullable(ppth).map(p -> {
            int trenner = p.indexOf('|');
            return trenner >= 0 ? p.substring(0, trenner) : p;
        });
    }

    private Optional<String> letzteStation(String ppth) {
        return Optional.ofNullable(ppth).map(p -> {
            int trenner = p.lastIndexOf('|');
            return trenner >= 0 ? p.substring(trenner + 1) : p;
        });
    }

    private <T> Optional<T> erstesElement(List<T> liste) {
        return liste != null ? liste.stream().findFirst() : Optional.empty();
    }
}
