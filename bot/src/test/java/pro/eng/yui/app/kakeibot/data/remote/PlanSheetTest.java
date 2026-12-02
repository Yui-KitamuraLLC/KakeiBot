package pro.eng.yui.app.kakeibot.data.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.time.LocalDate;

import net.dv8tion.jda.api.utils.data.DataArray;
import org.junit.jupiter.api.Test;
import pro.eng.yui.app.kakeibot.domain.model.Plan;

class PlanSheetTest {
    @Test
    void readsSavedPlansAndRetainsThePhysicalRowForUpdates() throws IOException {
        var single = new Plan("P-1", Plan.Type.IN,
                new Plan.Details("2026-12-19", false, "", "SALARY", "給料", 250_000, "=メモ"));
        var recurring = new Plan("P-2", Plan.Type.OUT,
                new Plan.Details("偶数月15日", true, "保険", "", "", 40_448, ""), "2026-01-01")
                .setPaid(LocalDate.parse("2026-02-15"), true)
                .markAlerted(LocalDate.parse("2026-04-15"));
        var annual = new Plan("P-3", Plan.Type.OUT,
                new Plan.Details("毎年2月末", true, "年会費", "", "", 0, ""), "2026-01-01");
        var rows = DataArray.empty().add(array(PlanSheet.HEADERS)).add(array(PlanSheet.values(single)))
                .add(DataArray.empty()).add(array(PlanSheet.values(recurring))).add(array(PlanSheet.values(annual)));

        var read = PlanSheet.readRows(rows);
        assertEquals(new PlanSheet.Entry(1, single), read.get(single.id()));
        assertEquals(new PlanSheet.Entry(3, recurring), read.get(recurring.id()));
        assertEquals(new PlanSheet.Entry(4, annual), read.get(annual.id()));

        rows.add(array(PlanSheet.values(recurring)));
        assertThrows(IOException.class, () -> PlanSheet.readRows(rows));
        assertThrows(IOException.class, () -> PlanSheet.readRows(DataArray.empty().add(DataArray.empty().add("別用途"))));
    }

    private static DataArray array(Iterable<?> values) {
        DataArray array = DataArray.empty();
        values.forEach(array::add);
        return array;
    }
}
