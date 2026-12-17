package pt.uminho.pentago.ingestion.proposal;

import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;

/** A proposal remains valid when only other feeds changed in the publication. */
public final class PublicationBase {
    private PublicationBase() {}
    public static boolean sameFeed(JdbcTemplate db,Object previous,Object current,String feed) {
        return Objects.equals(version(db,previous,feed),version(db,current,feed));
    }
    private static String version(JdbcTemplate db,Object publication,String feed) {
        if(publication==null)return null;
        var versions=db.queryForList("SELECT f.version_id FROM publication p JOIN dataset_feed f ON f.dataset_id=p.dataset_id WHERE p.id=? AND f.feed_id=?",String.class,publication,feed);
        return versions.isEmpty()?null:versions.getFirst();
    }
}
