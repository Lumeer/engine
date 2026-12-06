/*
 * Lumeer: Modern Data Definition and Processing Platform
 *
 * Copyright (C) since 2017 Lumeer.io, s.r.o. and/or its affiliates.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package io.lumeer.datafilters.storage

import io.lumeer.datafilters.datavalue.isTruthyStateValue
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Cases of the storage functions taken from lumeer-core/src/test/resources/constraint-vectors.json.gz (recorded from the
 * former Java implementation), so they are checked on JS too. The full vectors run in lumeer-core (ConstraintVectorsTest).
 */
class StorageValuesTest {

    private val storage = ValueStorage(JavaNumberFormat.english)

    /** BigDecimal.toString */
    private fun javaString(value: StoredNumber.DecimalValue): String {
        val unscaled = value.unscaled.trimStart('0').ifEmpty { "0" }
        val sign = if (value.negative && unscaled != "0") "-" else ""
        val adjusted = -value.scale.toLong() + (unscaled.length - 1)
        val text = if (value.scale >= 0 && adjusted >= -6) {
            when {
                value.scale == 0 -> unscaled
                unscaled.length > value.scale -> unscaled.substring(0, unscaled.length - value.scale) + "." + unscaled.substring(unscaled.length - value.scale)
                else -> "0." + "0".repeat(value.scale - unscaled.length) + unscaled
            }
        } else {
            (if (unscaled.length > 1) unscaled[0] + "." + unscaled.substring(1) else unscaled) + "E" + (if (adjusted >= 0) "+" else "") + adjusted
        }
        return sign + text
    }

    private fun tag(value: StoredValue): String? = when (value) {
        StoredValue.Unchanged -> null
        is StoredValue.Number -> when (val number = value.number) {
            is StoredNumber.LongValue -> "l:${number.value}"
            is StoredNumber.DoubleValue -> "d:${number.value}"
            is StoredNumber.DecimalValue -> "bd:${javaString(number)}"
        }
        else -> value.toString()
    }

    private fun sameTag(expected: String?, actual: String?): Boolean =
        if (expected != null && actual != null && expected.startsWith("d:") && actual.startsWith("d:")) {
            expected.substring(2).toDouble() == actual.substring(2).toDouble()
        } else {
            expected == actual
        }

    @Test
    fun numbers() {
        val failures = plain.filter { (input, expected) -> !sameTag(expected, tag(storage.encode(ValueKind.String, input))) }
        assertEquals(emptyList(), failures.map { "${it.first} -> ${tag(storage.encode(ValueKind.String, it.first))}, expected ${it.second}" })
    }

    @Test
    fun percentages() {
        val failures = percentages.filter { (input, expected) ->
            !sameTag(expected, tag(storage.encode(ValueKind.String, input, true, "Percentage", false, JavaNumberFormat.english.integerOnly())))
        }
        assertEquals(emptyList(), failures.map { it.first })
    }

    @Test
    fun dates() {
        val failures = dates.filter { (input, expected) -> parseStorageDate(javaTrim(input)) != expected }
        assertEquals(emptyList(), failures.map { "${it.first} -> ${parseStorageDate(javaTrim(it.first))}, expected ${it.second}" })
        val formatFailures = formattedDates.filter { (millis, expected) -> formatStorageDate(millis) != expected }
        assertEquals(emptyList(), formatFailures.map { "${it.first} -> ${formatStorageDate(it.first)}" })
    }

    @Test
    fun coordinates() {
        val failures = coordinates.filter { (input, expected) -> parseStorageCoordinates(input) != expected }
        assertEquals(emptyList(), failures.map { "${it.first} -> ${parseStorageCoordinates(it.first)}, expected ${it.second}" })
    }

    @Test
    fun selectNumbers() {
        val select = { value: String -> tag(storage.encode(ValueKind.String, value, true, "Select", false, JavaNumberFormat.english.integerOnly())) }
        assertEquals("l:5", select("5"))
        assertEquals("l:-5", select("-5"))
        assertEquals(null, select("05"))
        assertEquals(null, select(" 5"))
        assertEquals(null, select("1,000"))
        assertEquals(null, select("99999999999999999999"))
        assertEquals("d:NaN", select("NaN"))
    }

    @Test
    fun conversions() {
        val trueValues = listOf("true", "yes", "ano", "1").map { BOOLEAN_STORAGE_VALUES[it] }
        assertEquals(listOf(true, true, true, true), trueValues)
        assertEquals(false, BOOLEAN_STORAGE_VALUES["0"])
        assertEquals(listOf("a", " b", ""), javaSplit("a, b,,c", ',').take(2) + javaSplit(",", ',') + javaSplit("", ','))
        assertEquals(true, isTruthyStateValue("TRUE"))
        assertEquals(true, isTruthyStateValue("ano"))
        assertEquals(false, isTruthyStateValue("Ano"))
    }

    private val plain = listOf(
        "0" to "l:0",
        "0." to null,
        "12" to "l:12",
        "1E+5" to "l:1",
        "1E0" to "l:1",
        "1.5.5" to null,
        "1L" to null,
        "1 2" to null,
        ".e5" to null,
        "0.000000000000000000001" to "bd:1E-21",
        "05%" to null,
        "1.5e10%" to null,
        "TRUE" to null,
        "truee" to null,
        "2020-01-02T03:04:05.678GMT+01:00" to null,
        "2020-01-02T03:04:05.678GMT+013015" to null,
        "2020-01-02T03:04:05.678+1801" to null,
        "2020-01-02T03:04:05.678GMT+" to null,
        "2020-01-02" to null,
        "2021-02-32T00:00:00.000Z" to null,
        "0000-01-01T00:00:00.000Z" to null,
        "+292278994-08-17T07:12:55.808Z" to null,
        "2020-01-02T03:04:05.678Europe/Prague" to null,
        "49.5 16.6" to null,
        "0, 0" to null,
        "49.5, 16.6, 1" to null,
        "49°30'0\"N, 16°36'0\"E" to null,
        "49g30'N 16g36'E" to null,
        "49°30'n 16°36'e" to null,
        "49.5N, 16.6E" to null,
        "1f, 2" to null,
        "49" to "l:49",
        "180.1, 89" to null,
        "49.5 ,16.6" to null,
        "N 4 9;E16" to null,
        "N1234;E16" to null,
        "N4,5;E1,6" to null,
        "RED" to null,
        "grey" to null,
        "5 " to null,
        "1’000" to null,
        "9403,29338243" to "bd:9403.29338243",
        "85435" to "l:85435",
        "+2044,92" to null,
        "-25346435.11870E+178" to "bd:-25346435.11870",
        "329,1375" to "bd:329.1375",
        "67.173410E247 " to null,
        "43449868" to "l:43449868",
        "4049540876" to "l:4049540876",
        "-4984" to "l:-4984",
        "-1524377126.472" to "bd:-1524377126.472",
        "436177865525" to "l:436177865525",
        "364637588082.35791" to "bd:364637588082.35791",
        "-737895.137" to "bd:-737895.137",
        "+67200%" to null,
        "-158" to "l:-158",
        "6487198516%" to null,
        "-669075811801" to "l:-669075811801",
        "070153" to null,
        "+835189035" to null,
        " 629866" to null,
        "554203125602,69354669%" to null,
        "+126 " to null,
        "21837715304155147871405669" to "bd:21837715304155147871405669",
        "46" to "l:46",
        "2571792419" to "l:2571792419",
        "74929265.75439E+147" to "bd:74929265.75439",
        "9330829" to "l:9330829",
        "-6995%" to null,
        "4401248" to "l:4401248",
        "38" to "l:38",
        "1972-13-24T21:24:02.859GMT-03:30" to null,
        "1909-02-27T04:09:41.913+013045" to null,
        "2014-12-06T18:43:19.613GMT-03:30" to null,
        "2062-06-08T07:19:31.565+14" to null,
        "2041-02-07T00:36:26.410GMT-03:30" to null,
        "2049-08-11T23:23:48.717+013045" to null,
        "2082-01-23T15:36:03.757GMT+2" to null,
        "2044-00-06T22:29:02.644-1200" to null,
        "2087-12-32T18:31:15.821+013045" to null,
        "1955-00-13T24:43:38.457GMT-03:30" to null,
        "1926-10-05T07:03:38.154+013045" to null,
        "1951-07-29T02:14:03.662+14" to null,
        "1929-13-01T02:28:23.957GMT" to null,
        "8890-12-10T07:26:47.286+01" to null,
        "2005-06-17T12:33:03.900+01:00" to null,
        "4.95/-114.13708115821188" to null,
        "7°17'27\"S,153°37'43.13\"W" to null,
        "59.49855004063582/-141.42032" to null,
        "24°24'53\"S,56°44'45.47\"W" to null,
    )

    private val percentages = listOf(
        "1%" to "bd:0.01",
        "50 %" to "bd:0.50",
        "50%" to "bd:0.50",
        " 5 0 % " to "bd:0.50",
        "%" to null,
        "50%%" to null,
        "%50" to null,
        "1e2%" to "bd:1",
        "0.5%" to "bd:0.005",
        "-3%" to "bd:-0.03",
        "05%" to null,
        "abc%" to null,
        "1,5%" to "bd:0.015",
        "100%" to "bd:1.00",
        "12.345%" to "bd:0.12345",
        "0%" to "bd:0.00",
        "-0%" to "bd:0.00",
        "1e-3%" to "bd:0.00001",
        "9223372036854775807%" to "bd:92233720368547758.07",
        "99999999999999999999%" to "bd:999999999999999999.99",
        "1.5e10%" to "bd:150000000",
        "2,34e3%" to "bd:23.4",
        "+5%" to null,
        "5 0%" to "bd:0.50",
        "50\t%" to null,
        "50%\n" to "bd:0.50",
        " 50%" to null,
        "1.0%" to "bd:0.010",
        "1.50%" to "bd:0.0150",
        "hsl(0,100%,50%)" to null,
        "-24938146770%" to "bd:-249381467.70",
        "3855660180.85430823E-2%" to "bd:385566.018085430823",
        "294536806357.0571800%" to "bd:2945368063.570571800",
        "79369 %" to "bd:793.69",
        "11,6447573%" to "bd:0.116447573",
        "893986590%" to "bd:8939865.90",
        "142392879.81 %" to "bd:1423928.7981",
        "+67200%" to null,
        "+87636156.8874%" to null,
        "41835939,79274698E-275 %" to "bd:4.183593979274698E-270",
        "6487198516%" to "bd:64871985.16",
        "56272693177.5344308%" to "bd:562726931.775344308",
        " 29404835%" to "bd:294048.35",
        "2780714736052793348765%" to "bd:27807147360527933487.65",
        "554203125602,69354669%" to "bd:5542031256.0269354669",
        "8863.2%" to "bd:88.632",
        "408986743.003346%" to "bd:4089867.43003346",
        " 6967500189 %" to "bd:69675001.89",
        "30358582.0670%" to "bd:303585.820670",
        "84838%" to "bd:848.38",
        "-6995%" to "bd:-69.95",
        "4766.299%" to "bd:47.66299",
        "954711194,12%" to "bd:9547111.9412",
        "282355807%" to "bd:2823558.07",
        "-590023E281%" to "bd:-590023000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000",
    )

    private val dates = listOf(
        "2019-01-20" to null,
        "2020-01-02T03:04:05.678+0000" to 1577934245678L,
        "2020-01-02T03:04:05.678+0100" to 1577930645678L,
        "2020-01-02T03:04:05.678-0530" to 1577954045678L,
        "2020-01-02T03:04:05.678+01:00" to null,
        "2020-01-02T03:04:05.678+01" to 1577930645678L,
        "2020-01-02T03:04:05.678Z" to 1577934245678L,
        "2020-01-02T03:04:05.678z" to null,
        "2020-01-02T03:04:05.678GMT" to 1577934245678L,
        "2020-01-02T03:04:05.678GMT+1" to 1577930645678L,
        "2020-01-02T03:04:05.678GMT+01:00" to 1577930645678L,
        "2020-01-02T03:04:05.678GMT+1:30" to 1577928845678L,
        "2020-01-02T03:04:05.678GMT-05:00" to 1577952245678L,
        "2020-01-02T03:04:05.678GMT+01" to 1577930645678L,
        "2020-01-02T03:04:05.678GMT+0100" to null,
        "2020-01-02T03:04:05.678GMT+14" to 1577883845678L,
        "2020-01-02T03:04:05.678GMT+18" to 1577869445678L,
        "2020-01-02T03:04:05.678GMT+19" to null,
        "2020-01-02T03:04:05.678GMT+1:30:15" to 1577928830678L,
        "2020-01-02T03:04:05.678GMT+01:30:15" to 1577928830678L,
        "2020-01-02T03:04:05.678GMT+013015" to null,
        "2020-01-02T03:04:05.678GMT+1:3" to null,
        "2020-01-02T03:04:05.678UTC" to null,
        "2020-01-02T03:04:05.678UT" to null,
        "2020-01-02T03:04:05.678+1" to null,
        "2020-01-02T03:04:05.678+010" to null,
        "2020-01-02T03:04:05.678+01300" to null,
        "2020-01-02T03:04:05.678+013000" to null,
        "2020-01-02T03:04:05.678+01:30:00" to null,
        "2020-01-02T03:04:05.678+1800" to 1577869445678L,
        "2020-01-02T03:04:05.678+1801" to null,
        "2020-01-02T03:04:05.678+1900" to null,
        "2020-01-02T03:04:05.678+0160" to null,
        "2020-01-02T03:04:05.678-0000" to 1577934245678L,
        "2020-01-02T03:04:05.678-00" to 1577934245678L,
        "2020-01-02T03:04:05.678-00:00" to null,
        "2020-01-02T03:04:05.678 +0000" to null,
        "2020-01-02T03:04:05.678+01:3" to null,
        "2020-01-02T03:04:05.678+01:" to null,
        "2020-01-02T03:04:05.678+" to null,
        "2020-01-02T03:04:05.678GMT+" to null,
        "2020-01-02T03:04:05.678gmt" to null,
        "2020-01-02T03:04:05Z" to null,
        "2020-01-02T03:04:05.6Z" to null,
        "2020-01-02T03:04:05.67Z" to null,
        "2020-01-02T03:04:05.6789Z" to null,
        "2020-01-02T03:04:05.678912Z" to null,
        "2020-01-02T03:04:05.678912345Z" to null,
        "2020-01-02 03:04:05.678Z" to null,
        "2020-01-02t03:04:05.678Z" to null,
        "2020-01-02" to null,
        "2020-01-02T03:04Z" to null,
        "2020-01-02T03:04:05.678" to null,
        " 2020-01-02T03:04:05.678Z" to 1577934245678L,
        "2020-01-02T03:04:05.678Z " to 1577934245678L,
        "2020-02-29T00:00:00.000Z" to 1582934400000L,
        "2021-02-29T00:00:00.000Z" to 1614470400000L,
        "2021-02-30T00:00:00.000Z" to 1614470400000L,
        "2021-02-31T00:00:00.000Z" to 1614470400000L,
        "2021-04-31T00:00:00.000Z" to 1619740800000L,
        "2021-02-32T00:00:00.000Z" to null,
        "2021-13-01T00:00:00.000Z" to null,
        "2021-00-01T00:00:00.000Z" to null,
        "2021-01-00T00:00:00.000Z" to null,
        "2021-01-01T24:00:00.000Z" to 1609545600000L,
        "2021-01-01T23:60:00.000Z" to null,
        "2021-01-01T23:59:60.000Z" to null,
        "2021-1-01T00:00:00.000Z" to null,
        "2021-01-1T00:00:00.000Z" to null,
        "2021-01-01T1:00:00.000Z" to null,
        "0000-01-01T00:00:00.000Z" to null,
        "0001-01-01T00:00:00.000Z" to -62135596800000L,
        "-0001-01-01T00:00:00.000Z" to null,
        "+2020-01-01T00:00:00.000Z" to null,
        "10000-01-01T00:00:00.000Z" to null,
        "+10000-01-01T00:00:00.000Z" to 253402300800000L,
        "-10000-01-01T00:00:00.000Z" to null,
        "+1000000000-01-01T00:00:00.000Z" to null,
        "+292278994-08-17T07:12:55.807Z" to 9223372036854775807L,
        "-292275055-05-16T16:47:04.192Z" to null,
        "-292275056-01-01T00:00:00.000Z" to null,
        "1970-01-01T00:00:00.000Z" to 0L,
        "1969-12-31T23:59:59.999Z" to -1L,
        "02020-01-01T00:00:00.000Z" to null,
        "2020-01-02T03:04:05,678Z" to null,
        "2020-01-02T03:04:05.678+01:00[Europe/Prague]" to null,
        "2020-01-02T03:04:05.678Europe/Prague" to null,
        "2020-01-02T03:04:05.678+0000x" to null,
        "+0000-01-01T00:00:00.000Z" to null,
        "+00001-01-01T00:00:00.000Z" to -62135596800000L,
        "+12345678901234567890-01-01T00:00:00.000Z" to null,
        "12345678901234567890-01-01T00:00:00.000Z" to null,
        "8459-01-10T17:44:56.229+14" to 204773888696229L,
        "1972-13-24T21:24:02.859GMT-03:30" to null,
        "2037-09-30T12:23:03.632GMT" to 2137926183632L,
        "1943-10-01T23:42:36.088Z" to -828404243912L,
        "2062-01-05T19:47:49.435GMT+12:45:30" to 2903670139435L,
        "1979-09-09T11:36:52.119-1200" to 305768212119L,
        "2010-01-03T10:32:15.744+01:00" to null,
        "1927-02-11T19:27:40.984-1200" to -1353342739016L,
        "1906-13-25T00:18:27.338+1345" to null,
        "1974-05-03T09:33:30.551-1200" to 136848810551L,
        "2028-11-32T13:55:06.090GMT+2" to null,
        "1909-02-27T04:09:41.913+013045" to null,
        "1904-10-02T18:60:28.919+013045" to null,
        "2044-11-21T06:17:11.633+14" to 2363271431633L,
        "4151-05-08T23:10:20.807GMT" to 68836777820807L,
        "1947-12-15T07:12:47.562-0230" to -695744232438L,
        "1913-02-21T24:17:37.545+0000" to null,
        "1960-03-18T14:15:02.435GMT-03:30" to -308902497565L,
        "2058-03-19T11:03:39.402GMT-03:30" to 2783774019402L,
        "2048-00-17T23:13:05.024+01" to null,
        "1910-10-12T16:40:20.844+0000" to -1868858379156L,
        "2014-12-06T18:43:19.613GMT-03:30" to 1417903999613L,
        "2039-12-15T22:35:34.684GMT" to 2207601334684L,
        "1986-06-08T05:32:25.742-1200" to 518635945742L,
        "1955-11-16T02:09:58.313GMT+12:45:30" to -445862131687L,
        "1938-01-03T15:59:40.675GMT-03:30" to -1009600219325L,
        "1919-03-02T04:33:01.751GMT" to -1604258818249L,
        "4418-05-21T17:25:33.363Z" to 77263608333363L,
        "2060-05-27T04:12:49.471+0000" to 2852856769471L,
        "2059-01-13T18:20:33.400GMT+2" to 2809700433400L,
        "5612-00-26T23:03:34.185Z" to null,
        "2062-06-08T07:19:31.565+14" to 2916926371565L,
        "1912-00-22T00:43:00.604GMT+12:45:30" to null,
        "1958-03-31T02:41:06.709+14" to -371042333291L,
        "1948-01-18T22:07:27.206GMT+12:45:30" to -692807882794L,
        "1920-00-19T22:02:29.523+1345" to null,
        "2072-10-30T12:10:05.301-0230" to 3245064005301L,
        "1982-11-29T03:49:59.129GMT+12:45:30" to 407343869129L,
        "1927-00-20T03:36:54.241+01" to null,
        "7499-09-04T16:28:27.591+01" to 174499716507591L,
        "2091-05-00T21:23:19.440-1200" to null,
        "2041-02-07T00:36:26.410GMT-03:30" to 2243822786410L,
        "1933-11-07T20:09:42.831GMT+12:45:30" to -1140798947169L,
        "2042-07-18T19:48:20.330+1345" to 2289276200330L,
        "2097-04-06T23:20:43.554+013045" to null,
        "2078-10-05T24:58:53.745+01:00" to null,
        "2082-11-17T10:60:19.754+01" to null,
        "2074-03-19T01:35:30.897GMT+12:45:30" to 3288603000897L,
        "2081-09-13T08:53:11.978GMT-03:30" to 3524991791978L,
        "2082-09-04T17:43:02.203+0100" to 3555765782203L,
        "2006-12-32T21:07:18.807+0000" to null,
        "2049-08-11T23:23:48.717+013045" to null,
        "2033-11-20T14:48:24.665GMT+12:45:30" to 2016064974665L,
        "1977-01-14T01:21:08.788GMT" to 222052868788L,
        "2093-13-07T07:33:26.525+14" to null,
        "2053-05-09T18:18:44.072+1345" to 2630378024072L,
        "5397-07-04T01:40:06.290+01" to 108161656806290L,
        "7005-01-02T08:16:13.149-0230" to 158889379573149L,
        "8484-04-32T06:25:41.346-0230" to null,
        "2003-09-05T03:36:21.418GMT+2" to 1062725781418L,
        "2028-10-08T22:03:04.589Z" to 1854655384589L,
        "2082-01-23T15:36:03.757GMT+2" to 3536400963757L,
        "2067-04-29T00:31:12.779-1200" to 3071305872779L,
        "1968-13-09T01:21:27.003+01:00" to null,
        "1988-06-10T07:09:27.524GMT-03:30" to 581942367524L,
        "2049-02-00T12:60:53.230+013045" to null,
        "1979-11-26T00:05:45.863GMT+2" to 312415545863L,
        "2098-01-10T00:17:03.338+013045" to null,
        "1960-02-28T15:43:13.536+013045" to null,
        "2027-09-16T02:30:25.294GMT+2" to 1821054625294L,
        "6519-02-12T07:58:05.399+0000" to 143556220685399L,
        "2044-00-06T22:29:02.644-1200" to null,
        "2077-02-02T18:30:31.003GMT-03:30" to 3379528831003L,
        "7050-06-22T15:57:51.733GMT+2" to 160324235871733L,
        "1143-01-30T10:09:51.278+013045" to null,
        "2048-03-24T13:15:13.448GMT-03:30" to 2468681113448L,
        "1577-04-07T23:16:36.370+01" to -12393481403630L,
        "1923-00-04T23:36:60.029+1345" to null,
        "1377-08-14T22:16:11.480-1200" to -18693639828520L,
        "1903-05-21T19:12:25.215+013045" to null,
        "2000-02-03T18:55:50.878+0100" to 949600550878L,
        "2087-12-32T18:31:15.821+013045" to null,
        "2037-07-08T07:05:60.170+01:00" to null,
        "1980-12-12T07:24:32.760+0100" to 345450272760L,
        "1941-07-09T12:07:32.062+0000" to -898775547938L,
        "2073-00-04T20:59:52.968-0230" to null,
        "1988-12-32T05:46:01.566+1345" to null,
        "2062-13-22T19:48:21.480-0230" to null,
        "6704-04-04T00:05:39.876+01:00" to null,
        "2053-09-30T05:16:27.650GMT" to 2642822187650L,
        "1969-12-31T08:17:19.512GMT-03:30" to -43960488L,
        "1955-00-13T24:43:38.457GMT-03:30" to null,
        "2050-08-19T10:12:08.795GMT+12:45:30" to 2544470798795L,
        "3242-08-24T07:52:22.242+0000" to 40160821942242L,
        "1956-13-00T08:49:40.905+01" to null,
        "6117-05-09T01:00:08.209-0230" to 130877782208209L,
        "1921-09-10T21:59:38.193Z" to -1524448821807L,
        "2009-05-05T02:31:57.402+013045" to null,
        "1927-12-30T23:38:03.527-1200" to -1325506916473L,
        "2040-05-11T21:49:11.794+013045" to null,
        "2020-13-03T19:24:45.022GMT+12:45:30" to null,
        "1926-10-05T07:03:38.154+013045" to null,
        "1955-03-14T08:29:04.823GMT+12:45:30" to -467180185177L,
        "1947-11-14T03:47:37.889-0230" to -698434942111L,
        "3160-06-10T21:59:45.609GMT-03:30" to 37566725385609L,
        "1938-03-06T04:36:46.236+01" to -1004300593764L,
        "7528-00-02T21:04:22.968+013045" to null,
        "2060-04-01T21:56:32.696-0230" to 2848091192696L,
        "1954-02-25T06:38:31.474+013045" to null,
        "9099-03-04T05:56:46.346GMT-03:30" to 224974920406346L,
        "3877-00-22T08:03:34.757-0230" to null,
        "1951-07-29T02:14:03.662+14" to -581600756338L,
        "2032-11-23T20:10:24.681-0230" to 1984862424681L,
        "1932-09-08T13:10:30.572+0000" to -1177498169428L,
        "3383-11-13T20:35:59.837+14" to 44617329359837L,
        "2062-00-21T08:07:48.397+14" to null,
        "1989-00-00T02:05:53.546+0100" to null,
        "2016-13-11T10:30:34.461+01:00" to null,
        "2073-13-04T18:03:18.594GMT+2" to null,
        "1979-12-24T24:36:38.636-1200" to null,
        "9937-01-19T01:50:59.626GMT" to 251415798659626L,
        "1929-13-01T02:28:23.957GMT" to null,
        "8874-05-27T20:28:28.844GMT-03:30" to 217881964708844L,
        "1980-08-30T15:19:56.498-1200" to 336539996498L,
        "1962-12-21T16:17:23.587GMT+2" to -221823756413L,
        "2050-07-01T16:29:53.320+013045" to null,
        "2047-07-09T01:01:10.153-1200" to 2446290070153L,
        "1919-03-00T11:31:19.794GMT" to null,
        "2067-13-18T01:10:04.407+0100" to null,
        "2011-13-26T11:06:45.948-1200" to null,
        "1924-13-01T07:41:03.075Z" to null,
        "8890-12-10T07:26:47.286+01" to 218403844007286L,
        "1951-09-10T10:10:13.396GMT" to -577806586604L,
        "1986-03-28T07:37:25.162-1200" to 512422645162L,
        "1953-06-20T11:35:58.925+1345" to -521777341075L,
        "1934-05-32T19:04:36.891+14" to null,
        "1957-10-13T06:07:09.572-1200" to -385537970428L,
        "2063-02-26T01:05:13.683GMT+12:45:30" to 2939631583683L,
        "2082-09-17T21:36:58.771+013045" to null,
        "2066-06-05T19:07:48.652GMT" to 3042990468652L,
        "1930-13-01T18:43:17.503Z" to null,
        "2005-06-17T12:33:03.900+01:00" to null,
        "5500-11-25T00:29:35.276Z" to 111424379375276L,
        "6000-08-08T15:53:02.563-1200" to 127193601182563L,
        "2088-13-23T01:25:14.255+01" to null,
        "1988-06-06T17:54:23.324+013045" to null,
        "1972-13-05T09:44:38.831GMT" to null,
        "1914-00-08T15:37:40.105+01" to null,
        "2055-01-00T02:15:05.991-1200" to null,
        "1970-12-17T21:49:39.721GMT-03:30" to 30331179721L,
    )

    private val formattedDates = listOf(
        0L to "1970-01-01T00:00:00.000+0000",
        -1L to "1969-12-31T23:59:59.999+0000",
        -62135596800001L to "0001-12-31T23:59:59.999+0000",
        2145776300266L to "2037-12-30T08:58:20.266+0000",
        1921677453193L to "2030-11-23T15:17:33.193+0000",
        -760425849009L to "1945-11-26T18:35:50.991+0000",
        3578132171323L to "2083-05-21T13:36:11.323+0000",
        2976026072876L to "2064-04-21T17:54:32.876+0000",
        397417360393L to "1982-08-05T17:42:40.393+0000",
        1278660965795L to "2010-07-09T07:36:05.795+0000",
        3049315395507L to "2066-08-18T00:03:15.507+0000",
        3675550714081L to "2086-06-22T02:18:34.081+0000",
        -285336511081L to "1960-12-16T11:51:28.919+0000",
        1868359274274L to "2029-03-16T12:41:14.274+0000",
        2635079461606L to "2053-07-02T14:31:01.606+0000",
        3244418130428L to "2072-10-23T03:15:30.428+0000",
        2394904439866L to "2045-11-21T19:13:59.866+0000",
        -719144083784L to "1947-03-19T13:45:16.216+0000",
        739416666702L to "1993-06-07T01:31:06.702+0000",
        3111912318088L to "2068-08-11T12:05:18.088+0000",
        1460351985228L to "2016-04-11T05:19:45.228+0000",
        898014562817L to "1998-06-16T16:29:22.817+0000",
        1816643541384L to "2027-07-26T23:12:21.384+0000",
        2591944372707L to "2052-02-19T08:32:52.707+0000",
        -890046955212L to "1941-10-18T12:44:04.788+0000",
        -478222539182L to "1954-11-06T00:24:20.818+0000",
        -734730438694L to "1946-09-20T04:12:41.306+0000",
        3164953238918L to "2070-04-17T09:40:38.918+0000",
        -449775921093L to "1955-10-01T06:14:38.907+0000",
        1069878615154L to "2003-11-26T20:30:15.154+0000",
        2235827125672L to "2040-11-06T15:05:25.672+0000",
        3072348188228L to "2067-05-11T14:03:08.228+0000",
        998452749655L to "2001-08-22T03:59:09.655+0000",
        2469583272388L to "2048-04-04T03:21:12.388+0000",
        3989837966350L to "2096-06-06T16:19:26.350+0000",
        355057175561L to "1981-04-02T10:59:35.561+0000",
        669760010937L to "1991-03-23T20:26:50.937+0000",
        -182951089663L to "1964-03-15T12:15:10.337+0000",
        975413387372L to "2000-11-28T12:09:47.372+0000",
        -418003028221L to "1956-10-03T00:02:51.779+0000",
    )

    private val coordinates = listOf<Pair<String, Pair<Double, Double>?>>(
        "0,5" to null,
        "2,34" to null,
        "2,34e3" to null,
        "1,5E-10" to null,
        "1,5,5" to null,
        "1 000" to (1.0 to 0.0),
        "1,000" to (1.0 to 0.0),
        "1.000,5" to (1.0 to 5.0),
        "1 2" to null,
        "1,e5" to null,
        "1/2" to null,
        " 5 0 % " to null,
        "1,5%" to null,
        "2,34e3%" to null,
        "5 0%" to null,
        "2020-01-02T03:04:05.678 +0000" to null,
        "2020-01-02 03:04:05.678Z" to null,
        "2020-01-02T03:04:05,678Z" to null,
        "49.5, 16.6" to (49.5 to 16.6),
        "49.5,16.6" to (49.5 to 16.6),
        "49,5;16,6" to (49.5 to 16.6),
        "49.5;16.6" to (49.5 to 16.6),
        "49.5 16.6" to (49.5 to 16.6),
        "49.5/16.6" to (49.5 to 16.6),
        "-49.5, -16.6" to (-49.5 to -16.6),
        "16.6, 49.5" to (16.6 to 49.5),
        "100, 50" to (50.0 to 100.0),
        "50, 100" to (50.0 to 100.0),
        "100, 100" to null,
        "91, 181" to null,
        "-91, 10" to (10.0 to -91.0),
        "0,0" to null,
        "0, 0" to null,
        "0.0, 0.0" to (0.0 to 0.0),
        "90, 180" to (90.0 to 180.0),
        "-90, -180" to (-90.0 to -180.0),
        "90.000001, 0" to (0.0 to 90.000001),
        "49.1234567, 16.1" to null,
        "49.123456, 16.123456" to (49.123456 to 16.123456),
        "49.12345678, 16.1" to null,
        "49,123456, 16,5" to null,
        "49,5, 16,5" to null,
        "49.5, 16.6, 1" to null,
        "49.5 , 16.6" to (49.5 to 16.6),
        " 49.5, 16.6" to (49.5 to 16.6),
        "49.5, 16.6 " to (49.5 to 16.6),
        "49.5,, 16.6" to null,
        "1.2.3,4" to (4.0 to 123.0),
        "1.234,5;16" to null,
        "1.234.567;16" to null,
        "N49°30'0\" E16°36'0\"" to (49.5 to 16.6),
        "49°30'0\"N 16°36'0\"E" to (49.5 to 16.6),
        "49°30'0\"N, 16°36'0\"E" to (49.5 to 16.6),
        "49°30'N 16°36'E" to (49.5 to 16.6),
        "49°30'0\"S 16°36'0\"W" to (-49.5 to -16.6),
        "16°36'0\"E 49°30'0\"N" to (49.5 to 16.6),
        "49d 30m 0s N 16d 36m 0s E" to (49.5 to 16.6),
        "49d30m0sN16d36m0sE" to (49.5 to 16.6),
        "49 30 0 N 16 36 0 E" to (49.5 to 16.6),
        "49°30.5'N 16°36.25'E" to (49.508333 to 16.604167),
        "49°30'15.5\"N 16°36'1,25\"E" to (49.504306 to 16.600347),
        "49º30'N 16º36'E" to (49.5 to 16.6),
        "49g30'N 16g36'E" to (49.5 to 16.6),
        "49o30'N 16o36'E" to (49.5 to 16.6),
        "49°30′N 16°36′E" to (49.5 to 16.6),
        "49°30´N 16°36´E" to (49.5 to 16.6),
        "49°30’N 16°36’E" to (49.5 to 16.6),
        "49°30'15″N 16°36'1″E" to (49.504167 to 16.600278),
        "49°30'15''N 16°36'1''E" to (49.504167 to 16.600278),
        "49°N 16°E" to (49.0 to 16.0),
        "49°30'N 16°36'O" to (49.5 to 16.6),
        "49°30'N 16°36'W" to (49.5 to -16.6),
        "49°30'n 16°36'e" to (49.5 to 16.6),
        "49°30'N;16°36'E" to (49.5 to 16.6),
        "49°30'N/16°36'E" to (49.5 to 16.6),
        "49°30'N,16°36'E" to (49.5 to 16.6),
        "49°30'N 16°36'N" to null,
        "49°30'E 16°36'E" to null,
        "99°30'N 16°36'E" to (16.6 to 99.5),
        "49°70'N 16°36'E" to null,
        "N49.5 E16.6" to (49.5 to 16.6),
        "N 49.5, E 16.6" to (49.5 to 16.6),
        "49.5N, 16.6E" to (49.5 to 16.6),
        "49.5N 16.6E" to (49.5 to 16.6),
        "N49°30.5' E16°36.25'" to (49.508333 to 16.604167),
        "49 30 N, 16 36 E" to (49.5 to 16.6),
        "S49.5, W16.6" to (-49.5 to -16.6),
        "49.5S, 16.6W" to (-49.5 to -16.6),
        "49.5S;16.6W" to (-49.5 to -16.6),
        "49°30'0\"N, 16.6" to (49.5 to 16.6),
        "49.5, 16°36'E" to (49.5 to 16.6),
        "1d, 2d" to (1.0 to 2.0),
        "1f, 2" to (1.0 to 2.0),
        "0x10, 5" to null,
        "1e1, 5" to (10.0 to 5.0),
        "1E-3, 5" to (0.001 to 5.0),
        "+49.5, +16.6" to (49.5 to 16.6),
        "49.5000000, 16.6" to (49.5 to 16.6),
        "49.5, 16.60000001" to null,
        "4,5" to null,
        "1, 2" to null,
        "1;2" to null,
        "-0, -0" to null,
        "-0.0, 5" to null,
        "180, 90" to (90.0 to 180.0),
        "180.1, 89" to null,
        "-180, 90" to (90.0 to -180.0),
        "1.0000005, 2" to null,
        "0.0000005, 0" to null,
        "0.0000015, 0.0000025" to null,
        "45.0000015, 45.0000025" to null,
        "12.3456785, 1" to null,
        "49,5,16,6" to null,
        "49.5,16.6," to null,
        ",49.5,16.6" to null,
        "49.5 ,16.6" to (49.5 to 16.6),
        "49.5 ; 16.6" to (49.5 to 16.6),
        " 49.5 16.6 " to null,
        "N49.5, E16.6" to (49.5 to 16.6),
        "N49,5; E16,6" to (49.5 to 16.6),
        "S 49.5; W 16.6" to (-49.5 to -16.6),
        "49.5 N; 16.6 E" to (49.5 to 16.6),
        "N 49°30'; E 16°36'" to (49.5 to 16.6),
        "n49.5;e16.6" to (49.5 to 16.6),
        "N1.234,5;E16" to null,
        "N 4 9;E16" to null,
        "N49.5d;E16.6d" to (49.5 to 16.6),
        "N49 30;E16 36" to (49.5 to 16.6),
        "N49 30 15;E16 36 1" to (49.504167 to 16.600278),
        "N49°30'15.5\";E16°36'1.25\"" to (49.504306 to 16.600347),
        "N 49° 30' 15.5'';E 16° 36' 1.25''" to (49.504306 to 16.600347),
        "N49.5º;E16.6º" to (49.5 to 16.6),
        "N49.5o;E16.6o" to (49.5 to 16.6),
        "N49.5g;E16.6g" to (49.5 to 16.6),
        "N123;E16" to null,
        "N1234;E16" to null,
        "N12345;E16" to null,
        "N 9;E16" to null,
        "N49.5;W16.6" to (49.5 to -16.6),
        "N49.5;O16.6" to (49.5 to 16.6),
        "E49.5;N16.6" to null,
        "S49.5;S16.6" to null,
        "49.5N;16.6W" to (49.5 to -16.6),
        "N-49.5;E16.6" to null,
        "N49.5 ;E16.6" to (49.5 to 16.6),
        "N4,5;E1,6" to (4.5 to 1.6),
        "N4.5e1;E16" to null,
        "N49°61';E16" to null,
        "N49°30'61\";E16" to null,
        "N49°7'5\";E16°3'" to (49.118056 to 16.05),
        "N49°07'05\";E016°03'" to (49.118056 to 16.05),
        "rgb(255,0,0)" to null,
        "hsl(0,100%,50%)" to null,
        "5,0" to null,
        "9403,29338243" to null,
        "71,76e-199" to null,
        "+2044,92" to null,
        "-724,15008140681538715828468241657917808927540%" to null,
        "932,8648705242458 " to null,
        "4,02E+3496%" to null,
        "6,98978071" to null,
        "329,1375" to null,
        "55035,6338" to null,
        "209,0324954764252469450029397341772527099412" to null,
        "777917740334,22396001396807771259138600593" to null,
        " 31,2" to (31.0 to 2.0),
        "0999,0093804E+2274" to null,
        "10,16170822" to null,
        "11,6447573%" to null,
        "3424278661,480077" to null,
        "+64289086963396928445008470020332575094886,1" to null,
        "7977,729673944982791041457625436489" to null,
        "6873990,2375103 " to null,
        "676,077209" to null,
        "+434,2" to null,
        "4308844675080724740826,3221153" to null,
        "03,9" to null,
        "74425218,11551" to null,
        "5667588142,8943" to null,
        "41835939,79274698E-275 %" to null,
        "6943,03453897E+82" to null,
        "470606948973,57627310" to null,
        "339518571,858" to null,
        "7080,350" to null,
        "3945547778,58" to null,
        "96444838,96907555695664927491418561006789921670 " to null,
        "825721117747,6" to null,
        " 925,558345" to null,
        "554203125602,69354669%" to null,
        "8,2" to null,
        "15,1855e3825" to null,
        "3,37" to null,
        "45858,01535e-5500" to null,
        "673950604369911646316570503376,6802" to null,
        "8332615,03336" to null,
        "648996523,4016928" to null,
        "4673497,028057799260142758306923860477153e232" to null,
        "488162640,38536" to null,
        "954711194,12%" to null,
        "10.03,-109.03" to (10.03 to -109.03),
    )

    @Test
    fun decimal128() {
        fun fits(unscaled: String, scale: Int, negative: Boolean = false) = fitsDecimal128(StoredNumber.DecimalValue(negative, unscaled, scale))
        assertEquals(true, fits("1", -6111))
        assertEquals(true, fits("1", -6144)) // clamped: 10^33 E6111
        assertEquals(false, fits("1", -6145))
        assertEquals(true, fits("0", -7000))
        assertEquals(true, fits("1234567890123456789012345678901234", 0))
        assertEquals(false, fits("12345678901234567890123456789012345", 0)) // inexact rounding
        assertEquals(true, fits("12345678901234567890123456789012340", 0))
        assertEquals(true, fits("10", 6177))
        assertEquals(false, fits("1", 6177))
        assertEquals(true, fits("1", 6176))
    }

    @Test
    fun points() {
        fun point(lat: Double, lng: Double) = storagePointString(StorageInput(ValueKind.Point, null, pointCoordinates = listOf(lat, lng)))
        assertEquals("0.1, 10000000", point(0.1, 1e7))
        assertEquals("0.0000001, -2.5", point(1e-7, -2.5))
        fun document(vararg coordinates: Any?) = storagePointString(StorageInput(ValueKind.Other, null, document = mapOf("type" to "Point", "coordinates" to arrayListOf(*coordinates))))
        assertEquals("1.0, 2.5", document(1.0, 2.5))
        assertEquals("1.0E-5, 1.0E7", document(1e-5, 1e7))
        assertEquals(null, storagePointString(StorageInput(ValueKind.Other, null, document = mapOf("type" to "Polygon", "coordinates" to arrayListOf(1.0, 2.0)))))
    }
}
