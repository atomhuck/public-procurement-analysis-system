package ru.sfedu.procurement;

import java.util.*;
import org.junit.jupiter.api.Test;
import ru.sfedu.procurement.catalog.ProfileRules;
import ru.sfedu.procurement.web.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogApiTest extends CatalogTest {
    @Test void amountAndBookmark() {
        var result=new CatalogApiController(catalog,new ProfileRules()).search(Map.of("planYear","2026","year","2027"));
        assertEquals("500.00",((Map<?,?>)result.get("summary")).get("total"));
        long track=jdbc.queryForObject("insert into position_track(plan_number,state) select number,'confirmed' from plan returning id",Long.class);
        jdbc.update("update position set track_id=?",track);
        var api=new FavoritesController(app);
        api.save(track,new FavoritesController.Original(1));
        api.save(track,new FavoritesController.Original(1));
        assertEquals(1,((List<?>)api.list()).size());
        jdbc.update("update position_track set state='review'");
        assertNull(((Map<?,?>)((List<?>)api.list()).getFirst()).get("positionId"));
        api.remove(track);
        assertTrue(((List<?>)api.list()).isEmpty());
    }

    @Test void emptyPageRetainsSummary(){
        var view=new CatalogApiController(catalog,new ProfileRules()).search(Map.of("page","2","okpdPrefix","71"));
        assertEquals(List.of(),view.get("items"));
        assertEquals(1L,((Map<?,?>)view.get("summary")).get("positions"));
    }
}
