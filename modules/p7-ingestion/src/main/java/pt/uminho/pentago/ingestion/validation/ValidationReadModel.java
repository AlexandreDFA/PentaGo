package pt.uminho.pentago.ingestion.validation;

/** Read-only administrative aggregation, not a pipe between business filters. */
public final class ValidationReadModel {
    private ValidationReadModel() {}
    private static final String FIELDS = "operation_id,entity,record_key,severity,code,description,stage,file_name,field_name,"
        + "line_number,occurrence_count,blocking,sample_details,source,source_ref";
    public static final String ISSUES = "(SELECT id,"+FIELDS+" FROM validation_issue UNION ALL SELECT -id AS id,"
        +FIELDS+" FROM candidate_validation_issue) AS findings";
    public static final String REPORTS = "(SELECT * FROM validation_report UNION ALL SELECT * FROM candidate_validation_report) AS reports";
    public static final String AUDIT = "(SELECT * FROM preparation_audit UNION ALL SELECT * FROM candidate_preparation_audit) AS preparation";
}
