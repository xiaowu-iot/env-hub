[简体中文](../validity-emission.md) | English

# Data validity and emissions

The algorithms of HJ 212-2025 Annex G (valid data), 8.1.1 / 8.2.1 (correcting negative, zero and over-range values) and Annex D (emissions) are implemented in the platform and open source. This page explains how they are implemented, especially where the standard leaves room for interpretation. The platform provides results and queries only; it does no assessment ranking or reporting.

Results are under Monitoring → Data completeness: a site × hour calendar, the reasons behind each hour, and transmission and valid rates. Emissions are available through the API.

## 1. Hourly states

One state per unit, factor and hour:

| State | Meaning | Counts as valid |
|---|---|---|
| VALID | Valid | Yes |
| CORRECTED | Valid after correction (negative, zero, below-detection-limit or over-range values corrected by rule; the original is kept) | Yes |
| STOPPED | Shut down (not counted as due) | — |
| INVALID | Invalid | No |
| MISSING | No hourly data by the cutoff | No |

- Cutoff: one hour after the hour starts plus `eh.validity.grace-minutes` (20 minutes by default). Hours not yet due show as pending.
- Hours while a unit is disabled, before it is registered (or activated on 2025), or in which it is enabled or disabled part-way, are not counted as missing.

## 2. Two rule sets

| Unit | Site type | Rules |
|---|---|---|
| 2025 | Wastewater outlet, flue gas outlet | Full Annex G (section 3) |
| 2017, 2005, or any other site type (ambient air, surface water, noise, dust…) | — | Flags only: N → valid; F, M, C (plus Sd and B on 2025) → stopped; other flags → invalid; no data → missing |

## 3. Annex G (2025 wastewater and flue gas)

In order:

1. **Data flags** (tables 10 / 11): F → stopped; D, C, M, Td → invalid; St, Stc, Sth, Sd, B and Sr are production-condition flags and the data is judged normally; flags that do not exist in 2025 (such as S from 2017) → invalid.
2. **Over range, T**: for flue gas with an upper range limit registered in the ledger, corrected to the limit (CORRECTED), otherwise invalid; T on wastewater is invalid.
3. **A record without values** → invalid.
4. **Plausibility** (tables G.1 / G.2): wastewater temperature < -6 or > 50, pH ≤ 0 or ≥ 14; flue gas oxygen > 25% (not for oxygen-enriched combustion sites, set `eh.validity.oxygen-enriched-sites`), temperature < -40 or > 1800, moisture < 0 or > 100 → invalid.
5. **Process parameters** (G.1 c, G.4 a): 2111 furnace temperature should report 12 five-minute averages per hour; at least 11 valid (≥ 90%) makes the hour valid; all F → stopped.
6. **Zero wastewater flow** (8.2.1 f / g): every factor of that unit is stopped for the hour and the hour is not due.
7. **Corrections** (8.1.1 b, table 14):
   - Flue gas SO₂, NO, NO₂, CO₂, CO, NH₃, HCl, particulate matter and non-methane hydrocarbons follow the control limits and corrected values of table 14: values in (control limit, 0] are replaced by the corrected value; values below the control limit are treated as invalid (the standard does not say; this is our choice).
   - Below detection limit: corrected only for factors with a configured detection limit; the corrected value defaults to half the detection limit.
   - Wastewater corrections (the standard defers to HJ 356 without numbers) have **no built-in values**; configure them per local rules in `eh.validity.correction-rules`. Configured rules override table 14 for the same factor.
   - Flue gas values above the upper range limit are corrected to the limit; wastewater has no over-range correction.
8. **Flue gas flow parameters** (table G.2): if velocity, temperature, pressure or moisture is invalid or missing, the flow is invalid.
9. **Valid minutes** (G.3 b): for the main pollutants and flow of 2025 flue gas units, an hour needs at least 45 valid minute records (`eh.validity.gas-min-valid-minutes`, 0 to disable). Minute data is judged by flags only. A unit that uploads no minute data will have its main pollutants invalid every hour; that follows the standard, and you can set this to 0 if it does not fit your site.
10. **Main pollutant data groups** (G.1 b, G.2 a, G.3 a): flow missing or invalid in the same hour → pollutant invalid; flow stopped → pollutant stopped; for flue gas reporting converted concentrations, oxygen invalid or ≥ 21% (8.1.1 d, conversion impossible) → invalid.

Main pollutants = the built-in list (wastewater w01018 COD, w01020, w21003 ammonia nitrogen, w21011 total phosphorus, w21001 total nitrogen; flue gas a21026 SO₂, a21002 NOx, a34013 particulate matter, a21005 CO, a21024 HCl) plus the factors marked "counts towards emissions" in the site's factor settings.

**Not implemented**: G.4 b combined judgment for several boilers / facilities sharing one monitoring system; key process parameters starting with p other than furnace temperature (judged as ordinary factors); minute records flagged T are not counted as valid minutes.

## 4. Daily validity and rates

- **Daily validity**: valid hours ≥ 75% of due hours → valid. Due hours = the day's hours minus stopped hours (missing hours count). The standard states 75% only for main pollutants; the platform applies it to every factor and every version, 2017 included.
- **Rates** (counted per unit × factor × hour, stopped hours excluded):

| Figure | Formula |
|---|---|
| Transmission rate | received ÷ due (received = valid + invalid; due = valid + invalid + missing) |
| Valid rate | valid ÷ received |
| Valid transmission rate | valid ÷ due = transmission rate × valid rate |

The standard gives no formula for the valid transmission rate; this is the definition commonly used for automatic pollution source monitoring. The "valid rate" in the site list of the completeness page is a different summary: for each site and hour the worst factor state is taken first, then valid ÷ (valid + invalid + missing), which is closer to an hourly valid transmission rate. For exact figures of a site, use the rates in its details.

## 5. Emissions (Annex D)

Only main pollutants and flow of wastewater and flue gas sites, calculated together with validity.

- **Hourly volume**: the hourly cumulative flow Cou if reported, otherwise average flow × 1 hour (converted by the flow unit, e.g. L/s × 3.6 = m³/h).
- **Wastewater hourly emission** (D.5): hourly concentration × hourly volume × 10⁻³ (mg/L × m³ → kg), using the corrected value where corrected.
- **Flue gas hourly emission**: measured concentration × standard dry flow volume (mg/m³ × m³ → kg × 10⁻⁶). D.2 only refers to HJ 75 / HJ 76 without a formula; we use concentration × standard dry flow, not the converted concentration.
- **Daily emission**: the sum over valid (including corrected) hours; if a day has no valid hour, invalid hours are used and the result is marked as not derived from valid data (8.1.1 e, 8.2.1 d). Stopped and missing hours are excluded.
- **Daily average**: wastewater pollutants are flow-weighted (D.7); flue gas and flow use the arithmetic mean.
- Units come from the factor dictionary (2025 dictionary for 2025 units, 2017 otherwise); units overridden on site factors do not affect emissions.
- 2017 units are calculated by Annex D of 2025 as well.
- Reported daily Cou and Avg are stored alongside for comparison.

## 6. Recalculation and backfill

- When hourly data, refilled data or backfilled data is stored, those hours of the site are recalculated within seconds.
- Every 10 minutes the last 48 hours are recalculated in the background (`eh.validity.recalc-hours`), emissions included.
- The completeness page can recalculate by hand (up to 31 days) and backfill selected missing hours in one click (sending 2061 / 2051 / 2031); data that comes back is recalculated automatically.
- Automatic backfill is off by default; when on, it turns the missing hours of the last 3 days into backfill tasks at a fixed time each day (02:30 by default). Nothing is sent around the full hour (minute 58 to minute 5 by default) to avoid the units' upload peak. See `eh.backfill.*`.

## 7. API

| Endpoint | Description |
|---|---|
| `GET /api/v1/validity?siteId&month` | Site × hour calendar |
| `GET /api/v1/validity/detail?siteId&hour` | State, reasons, original and corrected values and flags of each factor in one hour |
| `GET /api/v1/validity/rate?siteId&month` | Transmission rate, valid rate, valid transmission rate, per factor |
| `GET /api/v1/validity/summary?month` | Summary per site |
| `POST /api/v1/validity/recalc` | Recalculate `{siteId, begin, end}` |
| `GET /api/v1/emission?siteId&period=HOUR\|DAY&begin&end` | Hourly / daily emissions |
| `POST /api/v1/backfill`, `GET /api/v1/backfill/tasks` | Backfill |

The completeness calendar is also in the open API: `GET /open/v1/validity`, see [open API](open-api.md).
