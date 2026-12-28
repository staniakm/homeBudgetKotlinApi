# Specyfikacja: lokaty, obligacje, akcje, IKE/IKZE, cykliczne zakupy

Status: element 1 (lokaty) zrealizowany, odebrany i wdrożony w wersji 0.0.20 (2026-12-26). Element 2 (obligacje): kroki 1-7 wdrożone w wersji 0.0.21 (2026-12-27), czeka na odbiór użytkownika.

## 1. Zasady pracy

- Pięć elementów realizujemy osobno, w kolejności z tego dokumentu. Kolejny zaczyna się po odbiorze poprzedniego.
- Każdy element jest podzielony na małe kroki. Krok to działający kod razem z testami.
- Przed każdym commitem przechodzi cały zestaw `./gradlew test`. Gdy coś padnie, nie ma commita.
- Jeden krok to jeden commit. Bez pusha i bez wdrożenia, chyba że o to poprosisz.
- Pracę dzielimy między subagentów: jeden pisze funkcję, drugi testy jednostkowe, trzeci integracyjne. Autor funkcji nie pisze ani nie zmienia jej testów, a testujący nie zmienia kodu aplikacji.
- TDD: testy powstają przed kodem, na podstawie specyfikacji. Najpierw muszą paść z braku funkcji, a dopiero potem powstaje kod, który je spełnia. Główna sesja koordynuje, sama uruchamia pełne testy i robi commit.
- Przebieg opisują skille `implement-step`, `unit-tests` i `integration-tests` w `.claude/skills`.
- Istniejące endpointy i ich odpowiedzi się nie zmieniają. Istniejących testów nie zmieniamy, żeby „przeszły”.
- Każdy element ma własny skrypt SQL, który tylko dodaje tabele. Uruchamiasz go ręcznie, po kopii bazy, a przed wdrożeniem. Testy wykonują dokładnie ten sam skrypt.

## 2. Podjęte decyzje

| Temat | Decyzja |
|---|---|
| Ceny akcji | Pobierane automatycznie z internetu |
| Cykliczne wpłaty | Automatyczny zakup instrumentu |
| Zmiany w bazie | Skrypt SQL uruchamiany ręcznie |
| Odsetki | Brutto, podatek 19% i netto; na konto wpływa netto; IKE/IKZE bez podatku |

## 3. Wspólne reguły

- Operacja, na którą brakuje środków, jest odrzucana (400), a saldo się nie zmienia. Jedyny wyjątek: korekta obligacji po wykupie wpisanym z opóźnieniem lub po poprawie stopy (sekcja 5).
- Zmiana salda i zapis operacji są w jednej transakcji. Ponowne uruchomienie rozliczenia niczego nie księguje drugi raz.
- `deductFromAccount=false` pozwala dopisać coś, co już posiadasz, bez pomniejszania salda.
- Odsetki netto trafiają do przychodów konta. Zwrot kapitału zmienia tylko saldo i nie jest przychodem.
- Rozliczenia uruchamiają się po starcie aplikacji i co 6 godzin, więc nocna przerwa w sieci ich nie pomija.

## 4. Element 1: lokaty

**Dane:** nazwa, konto, kwota, oprocentowanie roczne, data startu i końca, automatyczne przedłużenie, część odsetek zachowywana przy zerwaniu (0-100%, domyślnie 0%).

**Zachowanie:**
- Założenie lokaty pobiera kwotę z konta.
- Odsetki = kwota × stopa × liczba dni / 365.
- Koniec bez przedłużenia: kapitał i odsetki netto wracają na konto.
- Koniec z przedłużeniem: powstaje nowa lokata na ten sam okres i procent, powiększona o odsetki netto.
  - odsetki z przedłużenia nie są zapisywane jako przychód konta,
  - gdy lokata trwa pełne miesiące, nowa trwa tyle samo miesięcy; w pozostałych przypadkach tyle samo dni.
- Zakończona lokata, która została przedłużona, wskazuje swoją następczynię (`renewedDepositId`).
- Zaległe rozliczenia (po przestoju aplikacji) są nadrabiane z właściwymi datami końca, także kilka przedłużeń z rzędu.
- Zerwanie przed czasem: wraca kapitał i zachowana część odsetek netto. Można podać rzeczywiste odsetki brutto i podatek z banku.
- Lista lokat pokazuje tylko aktywne. Zakończone, z faktycznymi odsetkami i podatkiem, są na osobnej liście.
- Dla każdej aktywnej lokaty lista pokazuje zysk przy zerwaniu dzisiaj obok zysku na koniec okresu:
  - odsetki narosłe do dziś = kwota × stopa × dni od startu / 365,
  - zysk przy zerwaniu = narosłe odsetki × zachowana część, brutto, podatek i netto,
  - kwota, która wróciłaby na konto, oraz ile zysku netto tracisz względem trzymania do końca.
- Potencjalny zysk (na koniec i przy zerwaniu dzisiaj) jest liczony na żywo przy każdym zapytaniu i nie jest zapisywany w bazie. W bazie zostają tylko warunki lokaty oraz faktyczne odsetki i podatek po jej zakończeniu.

**API:** `GET /api/deposits`, `GET /api/deposits/closed`, `POST /api/deposits`, `PUT /api/deposits/{id}` (przedłużanie), `POST /api/deposits/{id}/close`

**Kroki:**
1. Tabela, zakładanie i lista lokat, pobranie kwoty z konta.
2. Wyliczanie odsetek, podatku i kwoty netto na koniec okresu oraz przy zerwaniu dzisiaj.
3. Zerwanie lokaty (na tych samych zasadach co podgląd) i zmiana ustawienia przedłużania.
4. Automatyczne rozliczenie w dniu końca, z przedłużeniem i bez.

## 5. Element 2: obligacje skarbowe

**Dane:** konto, typ (OTS, ROR, DOR, TOS, COI, EDO, ROS, ROD), seria, liczba sztuk o nominale 100 zł, cena zakupu za sztukę, data zakupu i wykupu, oprocentowanie okresów, marża, opłata za wcześniejszy wykup.

**Zachowanie:**
- Cena zakupu za sztukę jest opcjonalna i domyślnie wynosi 100 zł; niższą podaje się np. przy zamianie (99,90 zł). Z konta schodzi cena × liczba sztuk, a odsetki i wykup w terminie liczą się od nominału 100 zł.
- Datę wykupu i serię wylicza API z typu i daty zakupu. Seria to typ oraz miesiąc i rok wykupu, np. `TOS1229`.

| Typ | Okresy odsetkowe | Marża | Opłata |
|---|---|---|---|
| OTS | 1 × 3 miesiące | brak, stałe | brak |
| ROR | 12 × miesiąc | tak | tak |
| DOR | 24 × miesiąc | tak | tak |
| TOS | 3 × rok | brak, stałe | tak |
| COI | 4 × rok | tak | tak |
| EDO | 10 × rok | tak | tak |
| ROS | 6 × rok | tak | tak |
| ROD | 12 × rok | tak | tak |

- Koniec każdego okresu liczony jest od daty zakupu, a nie od końca poprzedniego okresu. Gdy w miesiącu nie ma takiego dnia, jest to ostatni dzień miesiąca. Dla obligacji rocznych kupionych 29 lutego to założenie, nie zapis z listu emisyjnego.
- Marżę i opłatę (w zł za sztukę) podaje użytkownik, bo zależą od emisji.
- Nie można dopisać obligacji, której wykup przypada dziś lub wcześniej.
- Aplikacja zapamiętuje dzień dopisania obligacji. Odsetki z datą wypłaty wcześniejszą niż ten dzień są tylko historią: nie zmieniają salda ani przychodów, bo te kwoty są już w saldzie. Odsetki z datą wypłaty równą temu dniu lub późniejszą są księgowane. Zasada nie zależy od `deductFromAccount`.
- ROR, DOR i COI wypłacają odsetki co okres. Pozostałe wypłacają je przy wykupie.
- Oprocentowanie zależne od inflacji lub stopy NBP wpisujesz dla kolejnych okresów. Dopóki go brakuje, wartość jest szacunkiem, a odsetki nie są księgowane.
- Błędnie dopisaną obligację można usunąć razem z okresami:
  - jeśli zakup pobrał pieniądze z konta, wraca dokładnie liczba sztuk × cena zakupu, jako zmiana salda, a nie przychód; jeśli nie pobrał, saldo się nie zmienia,
  - nie można usunąć obligacji wykupionej ani takiej, z której zaksięgowano już wypłatę,
  - ponowne usunięcie niczego nie oddaje drugi raz.
- Podgląd wcześniejszego wykupu pomniejsza odsetki o opłatę.
- Wcześniejszy wykup wymaga podania ceny za sztukę, która faktycznie wpływa na konto: z odsetkami, po opłacie i po podatku (np. 100,81 zł, ale też 99,50 zł). Na konto wpływa cena × liczba sztuk i nic więcej nie jest odejmowane.
- Można wykupić dowolną liczbę sztuk, także część zakupu, w kilku wykupach (decyzja użytkownika, 2026-12-26). Wycena i odsetki liczą się od pozostałych sztuk, a obligacja znika z aktywnych po wykupie wszystkich. Zysk (wpływ minus cena zakupu wykupionych sztuk) jest przychodem, a strata tylko zmniejsza wpływ na konto.
- Wykup wpisuje się z datą wpływu pieniędzy, nie dyspozycji.

**Wykup a wypłata odsetek** (decyzje użytkownika, 2026-12-26):
- Dzień wypłaty odsetek okresu to jego koniec, a gdy wypada w dzień wolny, najbliższy następny dzień roboczy. Dni wolne: soboty, niedziele i święta z ustawy o dniach wolnych od pracy (Dz.U. 2025 poz. 296); 24 grudnia dopiero od 1 lutego 2025 r. (Dz.U. 2024 poz. 1965).
- ROR, DOR i COI: jeśli pieniądze z wykupu wpłynęły najpóźniej w dniu wypłaty odsetek, odsetki są już w cenie. Jeśli później, są wypłacane osobno, także za wykupione sztuki. Wynika to z dnia ustalenia praw w listach emisyjnych, przy założeniu wpływu szóstego dnia roboczego po dyspozycji. Znane ryzyko: spóźniony przelew policzy odsetki dwa razy.
- Wykup wpisany po tym, jak aplikacja sama zaksięgowała odsetki lub wykup w terminie, koryguje te wypłaty w tej samej transakcji (krok 4).
- Korekta przechodzi także przy braku środków, więc saldo może spaść poniżej zera. Dotyczy to tylko tej korekty i korekty po poprawie stopy.
- Korekta zmienia pierwotny wpis przychodu i zachowuje jego datę.

**Wymagania dla kroku 4** (automatyczne wypłaty i korekta wykupu wpisanego z opóźnieniem):
- Odsetki okresu liczą się od sztuk kupionych minus wykupione z datą wpływu najpóźniej w dniu wypłaty.
- Rozliczane są także obligacje już zamknięte, jeśli mają nierozliczony okres z należnymi odsetkami.
- Wykup z datą przed terminem można wpisać także po automatycznym wykupie w terminie: ten automatyczny nie zmniejsza wtedy liczby pozostałych sztuk, tylko jest przeliczany lub wycofywany.
- Korekta przelicza odsetki od nowa dla właściwej liczby sztuk (nie odejmuje proporcjonalnie). Gdy należy się 0, wpis przychodu jest usuwany. Każda automatyczna wypłata musi więc pamiętać swój wpis przychodu.
- Korekta powstaje w tym samym commicie co automatyczne wypłaty.
- Przykład 1: ROR 100 szt., 4,00%, zakup 2026-10-15, zaksięgowane odsetki z 2026-12-15: 26,73 netto. Dnia 12-20 wpisany wykup 40 szt. po 99,70 z datą 12-10: wpływ 3988,00; odsetki 26,73 → 16,03 (korekta -10,70); saldo łącznie +3977,30.
- Przykład 2: TOS 10 szt. po 100, 4,40%, automatyczny wykup w terminie: brutto 137,90, podatek 26,21, na konto 1111,69. Potem wpisany wcześniejszy wykup 4 szt. po 109,00: wpływ 436,00, przychód 36,00. Pozostałe 6 szt.: brutto 82,74, podatek 15,73, na konto 667,01, przychód 111,69 → 67,01. Saldo łącznie -8,68; przy 5,00 na koncie schodzi do -3,68.

**Automatyczne rozliczenie (krok 4):**
- Odsetki okresu i wykup w terminie są księgowane z datą dnia wypłaty. Podatek to 19% kwoty brutto, w górę do grosza (Ordynacja podatkowa, art. 63 § 1a).
- Wykup w terminie obejmuje ostatnie odsetki ROR, DOR i COI oraz dyskonto (100 zł minus cena zakupu) i ma jeden podatek od całości (ustawa o PIT, art. 24 ust. 24). Cena zakupu wraca jako zmiana salda, reszta po podatku jest przychodem.
- Bez stopy nic się nie księguje. Wykup w terminie czeka na wszystkie potrzebne stopy, a obligacja pozostaje aktywna i pokazuje, których okresów brakuje. Po wpisaniu stopy zaległe wypłaty wchodzą od razu, każda raz.
- Rozliczenie automatyczne tylko dopisuje brakujące wypłaty. Zaksięgowane kwoty zmienia wyłącznie wykup lub poprawa stopy przez użytkownika.
- Gdy kwota wpisu przychodu została zmieniona ręcznie w bazie, korekta jest odrzucana.
- „Dziś” to zawsze data w strefie Europe/Warsaw.
- Rozliczenie działa po starcie i co 6 godzin, a dla jednej obligacji od razu po `PUT /rates` i `POST /redeem`. Obejmuje także obligacje zamknięte.
- Rozliczenie, wykup i zmiana stopy blokują wiersz obligacji, potem konto, i po blokadzie czytają stan od nowa. Jedna obligacja to jedna transakcja; jej błąd trafia do logu i nie blokuje pozostałych. Przy `PUT` i `redeem` błąd rozliczenia odrzuca całe żądanie.
- Korekta porównuje należne kwoty z zaksięgowanymi. Saldo zmienia różnica całej wypłaty: dla odsetek netto, dla wykupu w terminie cena zakupu + netto.
  - 0 należnych sztuk: wpis przychodu znika, okres wraca do nierozliczonego, a automatyczny wykup w terminie jest wycofywany.
  - Netto 0 przy posiadanych sztukach: rozliczone z tymi kwotami, bez wpisu przychodu.
  - Netto rośnie z 0: nowy wpis przychodu z datą dnia wypłaty.
- Ręcznie zmieniony wpis przychodu: błąd „Income entry of <seria> was changed outside the application”, bez zmian. Usunięcie wpisu blokuje klucz obcy.
- API: `periods[].settlement` (null albo date, grossInterest, tax, netInterest; w ostatnim okresie ROR, DOR i COI zawsze null), `missingRates` (numery okresów wstrzymujących należną wypłatę), `maturityPaymentDate` (dzień wypłaty wykupu, także w `/closed`). Wykup w terminie ma w `/closed` cenę null, a grossInterest obejmuje odsetki i dyskonto. `PUT /rates` obligacji zamkniętej zwraca quantity 0 i ifRedeemedToday null; nieznane id: „Bond does not exist”.
- Tabele: `income_id` (klucz obcy do `income`) w `bond_period` i `bond_redemption`; w `bond_redemption` warunek tax <= gross_interest i najwyżej jeden wykup w terminie na obligację. Krok 5 nie potrzebuje nowych kolumn.

Przykłady kroku 4 (brutto / podatek / netto lub kwota na konto):
- DOR 4,20%: 400 szt. 140,00 / 26,60 / 113,40; 140 szt. 49,00 / 9,31 / 39,69. Dwa zakupy tej samej serii osobno.
- ROR kupiony 2025-12-26, koniec 2026-12-26 (sobota): wykup z datą 2026-12-28.
- ROR 100 szt. po 99,90, ostatnia stopa 4,00%: 43,00 / 8,17, na konto 10024,83.
- OTS 100 szt. po 99,90, 0%: 10,00 / 1,90, na konto 9998,10. OTS 10 szt., 2,00%: 5,00 / 0,95, na konto 1004,05. COI 10 szt. po 99,90, ostatnia stopa 5,00%: 51,00 / 9,69, na konto 1040,31.
- EDO 10 szt. po 99,90, stopy 6,80% i 8 × 5,00%, okres 10 pusty, po terminie: aktywna, missingRates [10]. Po wpisaniu 5,00%: 657,80 / 124,99, na konto 1531,81. Poprawa na 6,00%: 673,60 / 127,99, na konto 1544,61, saldo +12,80.
- Poprawa stopy DOR 400 szt. z 4,80% na 4,20%: 129,60 → 113,40 netto, saldo -16,20, ta sama data wpisu.
- Obligacja zamknięta: ROR 100 szt., 4,00%, wypłata odsetek 2026-12-14, wykup całości z datą 12-15: 33,00 / 6,27 / 26,73 z datą 12-14.
- Ten sam ROR z marżą 0 i stopą 0%: rozliczony z 0,00 bez wpisu. Zmiana na 4,00%: saldo +26,73 i nowy wpis. Powrót do 0%: -26,73, wpis znika, okres nadal rozliczony.

**Wycena na dziś** (liczona na żywo, niezapisywana; wzory z listów emisyjnych z 2026 r.):
- Wartość jednej sztuki jest zaokrąglana do grosza (połówka w górę), a potem mnożona przez liczbę sztuk. `r` to stopa okresu, `a` liczba dni od początku okresu do dziś (bez dziś), `D` rzeczywista liczba dni okresu.

| Typ | Wartość sztuki |
|---|---|
| ROR, DOR | 100 × (1 + r × a / (D × 12)); zakończone okresy są już wypłacone |
| COI | 100 × (1 + r × a / D); zakończone okresy są już wypłacone |
| TOS, EDO, ROS, ROD | kapitał z odsetkami za zakończone okresy × (1 + r × a / D) |
| OTS | 100 × (1 + r × a / (D × 4)) |

- TOS ma dwa wzory (list emisyjny TOS0929):
  - w dniu wykupu: 100 × (1 + r)³, zaokrąglone raz (załącznik 1),
  - przed terminem: kapitał po zakończonych okresach jest zaokrąglany do grosza raz, z pełnej potęgi, np. 100 × (1 + r)² (załącznik 2).
- W listach pozostałych typów wzór na wcześniejszy wykup i na wypłatę w terminie zaokrągla tak samo.
- Założenie: liniowe narastanie odsetek OTS w trakcie okresu. List emisyjny podaje tylko odsetki w dniu wykupu.
- Założenie: gdy brakuje stopy potrzebnej do wyceny, używana jest ostatnia znana wcześniejsza, a wycena jest oznaczona jako szacunek.
- Opłata za wcześniejszy wykup: dla TOS, EDO, ROS i ROD nigdy nie przekracza narosłych odsetek; dla ROR, DOR i COI tylko w pierwszym okresie, a od drugiego jest pełna, więc wypłata może spaść poniżej 100 zł za sztukę. OTS wykupuje się po nominale, a odsetki przepadają.
- Wcześniejszy wykup jest możliwy po upływie 7 dni od zakupu i najpóźniej 20 dni przed terminem.
- Podgląd wykupu liczy odsetki do dziś; bank nalicza je jeszcze przez 5 dni roboczych od dyspozycji.
- Podatek w podglądzie to 19% od zysku po opłacie, razem z dyskontem (100 zł minus cena zakupu), zaokrąglony w górę do grosza od całości. Decyzja użytkownika (2026-12-26): podatek liczy się od całej wypłacanej kwoty, a nie od sztuki; dotyczy to też księgowania w kroku 4.

**Usuwanie błędnie dopisanej obligacji (krok 5):**
- `DELETE /api/bonds/{id}` usuwa trwale obligację razem z okresami. Sukces to 200 z pustą odpowiedzią. Usunięcie niczego nie rozlicza.
- Odmowa (400, bez żadnych zmian), sprawdzane w tej kolejności: brak obligacji („Bond does not exist”), jakikolwiek wykup, wcześniejszy lub w terminie („Redeemed bond cannot be deleted”), jakikolwiek rozliczony okres, także kwotą 0,00 („Bond with a booked payout cannot be deleted”), pieniądze do oddania na usunięte konto („Account does not exist”).
- Wypłatę należną, ale jeszcze niezaksięgowaną, usunięcie przekreśla (decyzja użytkownika D1a). Ryzyko: prawdziwa obligacja usunięta przez pomyłkę i dopisana ponownie po dniu wypłaty traci tę wypłatę, a po terminie nie da się jej dopisać.
- Obligację kupioną bez pobrania z konta można usunąć także wtedy, gdy konto jest usunięte (decyzja użytkownika D2a).
- `GET /api/bonds` oraz odpowiedzi `POST` i `PUT` mają nowe pole `deductedFromAccount`: czy zakup pobrał pieniądze z konta, więc czy usunięcie je odda.
- Usuwanie blokuje wiersz obligacji, potem konto, tak jak rozliczenie, wykup i zmiana stopy. Z dwóch równoczesnych usunięć udaje się jedno.

**Stopy okresów:** wpisuje się pełny procent roczny z marżą. Stopę można poprawić także po zaksięgowaniu odsetek i po zamknięciu obligacji, ale nie można jej usunąć. Decyzja użytkownika (2026-12-26): wypłata jest wtedy przeliczana, pierwotny wpis przychodu dostaje nową kwotę ze starą datą, a saldo może spaść poniżej zera. Okres musi zaczynać się najpóźniej w następnym miesiącu, a stopa od drugiego okresu nie może być niższa niż marża. Stóp OTS i TOS się nie zmienia.

**Ochrona przed podwójnym zapisem (krok 6):** dotyczy `POST /api/deposits`, `POST /api/bonds` i `POST /api/bonds/{id}/redeem` (powtórzony wykup części sztuk mógłby zapisać się drugi raz). Treść żądań i odpowiedzi się nie zmienia, a inne endpointy ignorują nagłówek.
- Klient może wysłać opcjonalny nagłówek `Idempotency-Key`: 16-100 znaków `A-Z a-z 0-9 - _`, wielkość liter ma znaczenie, zalecany UUID. Zły format, także pusty nagłówek lub dwa nagłówki, to 400 („Idempotency-Key must have 16 to 100 letters, digits, hyphens or underscores”). Bez nagłówka wszystko działa jak dotąd.
- Nowy klucz na każdą nową operację, ten sam przy ponawianiu aż do odpowiedzi 200. Dwa celowe, identyczne zakupy to dwa klucze. Po 409 klient odświeża listy i nie wysyła sam żądania z nowym kluczem.
- Ten sam klucz i ta sama treść: jeden zapis i jedno pobranie z konta. Kolejna odpowiedź to 200 z tym samym obiektem w stanie bieżącym, z wyceną na dziś, a nie kopia pierwszej odpowiedzi: lokata także po zerwaniu lub przedłużeniu (pierwotna, nie następczyni), obligacja z liczbą pozostałych sztuk, także 0, wykup jako ten sam wpis. Tak samo przy dwóch równoczesnych żądaniach. Powtórka działa też po północy, po wykupie wszystkich sztuk, przy braku środków i po usunięciu konta.
- Ta sama treść to te same pola po odczytaniu JSON: liczby według wartości (10 = 10.0), nazwa znak w znak, a pole pominięte różni się od podanego, także gdy podano wartość domyślną.
- Klucz jest jeden na całe API. Ten sam klucz z inną treścią, w innym endpoincie lub dla innej obligacji: 409 („Idempotency-Key was already used for a different request”), bez zmian.
- Powtórka po usunięciu obligacji: 409 („The item saved with this Idempotency-Key was deleted”), nic nie jest dopisywane (decyzja użytkownika D1a). Ponowne dopisanie wymaga nowego klucza.
- Nieudane żądanie (400 lub 500) nie zużywa klucza.
- Klucze są przechowywane bezterminowo, bez czyszczenia (decyzja użytkownika D2a).
- Klucz jest zapisywany w tej samej transakcji co zakup lub wykup, w tabeli `request_key` z osobnego skryptu `db/request-keys.sql` (ze skrótem treści, bez kwot i nazw). Skrypt uruchamiasz ręcznie przed wdrożeniem; bez niego żądania z kluczem kończą się błędem 500 i niczego nie zapisują. `deposits.sql` i `bonds.sql` się nie zmieniają.
- Ograniczenie: ochrona działa tylko, gdy klient wysyła klucz. Ta sama operacja wpisana na dwóch urządzeniach to dwa zapisy.

**Automatyczne pobieranie oprocentowania (krok 7):** dotyczy wszystkich typów zmiennych: ROR i DOR (stopa referencyjna NBP + marża) oraz COI, EDO, ROS i ROD (inflacja + marża).
- Aplikacja sama uzupełnia brakujące stopy okresów, gdy wartość zostanie ogłoszona. Nie nadpisuje wpisu ręcznego i nie zmienia okresu rozliczonego.
- Awaria lub zmiana formatu źródła nie blokuje aplikacji i niczego nie wpisuje: stopa zostaje pusta, a wycena jest szacunkiem. Podejrzana wartość jest odrzucana.
- Wpis ręczny zostaje jako zabezpieczenie, najlepiej raz dla całej serii.
- Widać, czy stopa została wpisana ręcznie, czy pobrana.
- Do źródeł wysyłane jest tylko zapytanie o dane publiczne, bez informacji o użytkowniku i jego obligacjach.
- ROR i DOR (listy emisyjne): stopa referencyjna NBP obowiązująca w 10. dniu roboczym przed 1. dniem miesiąca, w którym zaczyna się okres, plus marża. Stopa poniżej 0 liczy się jako 0.
- COI, EDO, ROS i ROD: wskaźnik cen dla 12 miesięcy ogłoszony przez GUS w miesiącu poprzedzającym pierwszy miesiąc okresu, plus marża. Wskaźnik poniżej 0 liczy się jako 0.
- Stopa okresu n jest wspólna dla całej serii.
- Źródła (publiczne, bez klucza i logowania): stopa referencyjna z plików `stopy_procentowe_archiwum.xml` i `stopy_procentowe.xml` z static.nbp.pl (bieżący służy tylko do kontroli archiwum), inflacja r/r z API api-sdp.stat.gov.pl (wskaźnik 1832 dla lat 2010-2025, 2728 od 2026). Stopy ogłasza też emitent (gov.pl/finanse/dlug-publiczny, obligacjeskarbowe.pl).
- ROR i DOR: stopa jest zapisywana najwcześniej 3 dni robocze po dniu ustalenia, żeby nie odczytać pliku sprzed aktualizacji NBP.
- COI, EDO, ROS i ROD: stopa jest zapisywana najwcześniej 16. dnia miesiąca poprzedzającego okres.
- Okres zaczynający się w marcu (COI, EDO, ROS, ROD): wskaźnik za styczeń jest w marcu poprawiany, a emitent zostaje przy wartości z lutego, więc aplikacja używa go tylko od 16. do ostatniego dnia lutego. Później okres zostaje pusty, do wpisania ręcznie z tabeli emitenta (decyzja użytkownika D1a).
- Uzupełniane są także okresy minione (decyzja użytkownika D2a). Warunki: typ zmienny, okres od drugiego, brak stopy, obligacja niezamknięta, początek okresu najpóźniej w następnym miesiącu.
- Po zapisaniu stóp aplikacja od razu dopisuje należne wypłaty; zaksięgowanych kwot nie zmienia.
- Zadanie działa 60 sekund po starcie i co 6 godzin. Gdy nie ma czego uzupełnić, nie ma żadnego zapytania do sieci; każdy plik i rok jest pobierany najwyżej raz na przebieg.
- Odrzucone (nic nie jest zapisywane, ostrzeżenie w logu, ponowna próba w następnym przebiegu):
  - NBP, całe źródło: błędny XML lub DOCTYPE, brak stopy referencyjnej, nieczytelna data lub liczba, daty nierosnące, koniec archiwum inny niż plik bieżący, stopa poza -2..25%, więcej niż 2 miejsca po przecinku, zmiana ponad 2 p.p. (brane są wpisy od 2020 r.),
  - GUS, cały rok: błędny JSON, inny wskaźnik, rok lub sposób prezentacji, powtórzony miesiąc,
  - GUS, pojedyncza wartość: poza 90-130, więcej niż 1 miejsce po przecinku, szacunek lub prognoza, brak poprzedniego miesiąca lub zmiana względem niego ponad 4 p.p.,
  - stopa z marżą ponad 100% lub z więcej niż 4 miejscami po przecinku.
- Połączenie do 5 s, odpowiedź do 10 s, tylko status 200, bez przekierowań, najwyżej 1 MB. Błąd zapytania kończy pytanie tego źródła w przebiegu, drugie działa dalej. Wyjątek: 404 z GUS oznacza brak danych tylko tego roku, pozostałe lata są nadal pobierane, a ten rok nie jest drugi raz pytany w przebiegu. 429, 5xx, inne statusy, przekroczony czas i błędy połączenia zatrzymują całe źródło. Między zapytaniami do GUS jest co najmniej 250 ms.
- `periods[].rateSource` w odpowiedziach obligacji: null (brak stopy), `MANUAL`, `NBP` lub `GUS`. Stopa zmieniona przez `PUT /rates`, także na tę samą wartość, staje się ręczna.
- Baza: kolumna `bond_period.rate_source` w `db/bonds.sql`. Istniejące bazy lokalne wymagają dodania kolumny lub odtworzenia tabel.
- Gdy stopa pojawi się po dacie wypłaty, zaległa wypłata jest księgowana raz, z właściwą datą (krok 4).

**API:** `GET /api/bonds`, `POST /api/bonds`, `PUT /api/bonds/{id}/rates`, `POST /api/bonds/{id}/redeem`, `GET /api/bonds/closed`, `DELETE /api/bonds/{id}`

**Kroki:**
1. Tabele, zakup i lista obligacji.
2. Wycena na dziś i wpisywanie oprocentowania okresów.
3. Wcześniejszy wykup.
4. Automatyczna wypłata odsetek i wykup w terminie.
5. Usuwanie błędnie dopisanej obligacji.
6. Ochrona przed podwójnym zapisem lokat i obligacji.
7. Automatyczne pobieranie oprocentowania okresów.

### Wdrożenie (2026-12-27, wersja 0.0.21)

- Przed wdrożeniem zrobiono kopię bazy. Skrypty `db/bonds.sql` i `db/request-keys.sql` są uruchomione na produkcji: nie uruchamiać ich ponownie.
- `apiUser` ma prawa SELECT, INSERT, UPDATE i DELETE na `public.income`.
- static.nbp.pl i api-sdp.stat.gov.pl są dostępne z sieci kontenera.
- Po wdrożeniu odczyty działają, a salda kont się nie zmieniły. Zakupów, wykupów ani wypłat na produkcji jeszcze nie sprawdzono.

**Do sprawdzenia później:** w drugiej połowie lutego 2027, czy GUS pokazuje wstępny wskaźnik za styczeń.

## 6. Element 3: akcje

**Dane:** konto, symbol (np. `PKN.WA`, `AAPL`), kupno lub sprzedaż, liczba, cena, waluta, kurs, prowizja, data.

**Zachowanie:**
- Zysk zrealizowany liczony jest metodą FIFO, a niezrealizowany według ostatniej ceny. Oba w PLN, z prowizjami.
- Nie można sprzedać więcej, niż się ma.
- Ceny pochodzą z Yahoo Finance, a kursy walut z NBP. Awaria źródła nie blokuje aplikacji: zostaje ostatnia cena z jej datą.
- Podatku od zysków z akcji aplikacja nie księguje (rozliczasz go w PIT-38).

**API:** `GET /api/stocks`, `GET` i `POST /api/stocks/transactions`, `POST /api/stocks/quotes/refresh`

**Kroki:**
1. Tabela transakcji, kupno, sprzedaż i historia.
2. Pozycje i zysk zrealizowany.
3. Pobieranie cen i kursów na żądanie.
4. Zysk niezrealizowany i automatyczne odświeżanie cen.

## 7. Element 4: IKE/IKZE

**Dane:** nazwa, właściciel, typ, saldo początkowe, wpłaty z bieżącego roku, działalność gospodarcza (wyższy limit IKZE).

**Zachowanie:**
- IKE/IKZE to zwykłe konto z oznaczeniem, więc można z niego kupować lokaty, obligacje i akcje, a istniejące przelewy na nie działają.
- Stan = gotówka + lokaty + obligacje + akcje.
- Przelew na IKE/IKZE liczy się do limitu rocznego. Wpłata ponad limit jest odrzucana.
- Limity na lata 2026 i 2027 są w skrypcie, kolejne dopisujesz przez API.

| Rok | IKE | IKZE | IKZE, działalność |
|---|---|---|---|
| 2026 | 28 260,00 zł | 11 304,00 zł | 16 956,00 zł |
| 2027 | 30 099,00 zł | 12 039,60 zł | 18 059,40 zł |

**API:** `GET` i `POST /api/retirement-accounts`, `GET` i `POST /api/retirement-accounts/{id}/contributions`, `PUT /api/retirement-accounts/limits`

**Kroki:**
1. Zakładanie konta i lista z gotówką.
2. Wpłaty i limity roczne, także przez istniejące przelewy.
3. Brak podatku od lokat i obligacji na tych kontach.
4. Pełny stan konta z wyceną instrumentów.

## 8. Element 5: cykliczne zakupy

**Dane:** konto źródłowe i inwestycyjne, kwota, częstotliwość, data startu i końca, akcja albo typ obligacji.

**Zachowanie:**
- W terminie kwota przechodzi na konto inwestycyjne i kupowane są całe sztuki po ostatniej znanej cenie. Reszta przechodzi na następny raz. Ułamkowe akcje są opcją.
- Zapis może różnić się od rzeczywistej transakcji u maklera. Aplikacja nie składa zleceń.
- Gdy brakuje środków, ceny lub limitu IKE/IKZE, próba jest powtarzana przez 7 dni, a potem termin jest pomijany. Każdy wynik widać w historii.

**API:** `GET` i `POST /api/investment-plans`, `PUT /api/investment-plans/{id}`, `GET /api/investment-plans/{id}/executions`

**Kroki:**
1. Tworzenie, lista, zmiana i wstrzymanie planu.
2. Automatyczny zakup akcji.
3. Automatyczny zakup obligacji.
4. Ponawianie, pomijanie i historia wykonań.

## 9. Poza zakresem

Dywidendy, edycja i usuwanie zapisanych operacji (wyjątek: usuwanie błędnie dopisanej obligacji), cykliczne zakładanie lokat, zmiany w aplikacji desktopowej.

## 10. Ryzyka

- Yahoo Finance nie ma oficjalnego, gwarantowanego API. Może przestać działać, dlatego źródło cen będzie wymienne. Symbole Twoich akcji są tam wysyłane.
- Podatek 19% od odsetek zaokrąglamy w górę do pełnego grosza (Ordynacja podatkowa, art. 63 § 1a). Odsetki brutto zaokrąglamy do najbliższego grosza; bank może liczyć je minimalnie inaczej.
