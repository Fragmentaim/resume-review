package cn.byfragments.resume.document;

import cn.byfragments.resume.render.Asset;
import cn.byfragments.resume.render.Page;

import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.UUID;

@Mapper
interface DocumentMapper {
    @Select("SELECT EXISTS (SELECT 1 FROM resume_versions WHERE storage_key=#{key})")
    boolean published(String key);

    String DOCUMENT = "d.id,d.title,d.current_version_id,d.created_at,d.updated_at";
    String VERSION = "id,document_id,storage_key,original_name,source,version_no,parent_version_id,name,created_at";

    @Select("SELECT " + DOCUMENT + """
        ,count(v.id) AS version_count FROM resume_documents d
        LEFT JOIN resume_versions v ON v.document_id=d.id
        WHERE d.owner_id=#{owner} GROUP BY d.id ORDER BY d.updated_at DESC,d.id DESC
        """)
    List<DocumentSummary> summaries(@Param("owner") UUID owner);

    @Select("SELECT " + DOCUMENT + """
        ,null::int AS version_count FROM resume_documents d
        WHERE d.owner_id=#{owner} AND d.id=#{id}::uuid
        """)
    DocumentSummary document(UUID owner, String id);

    @Select("SELECT " + VERSION + " FROM resume_versions WHERE document_id=#{id}::uuid ORDER BY version_no DESC")
    List<Version> versions(String id);

    @Select("""
        SELECT version_id,page_no,width,height,ocr_status FROM resume_pages
        WHERE version_id IN (SELECT id FROM resume_versions WHERE document_id=#{id}::uuid) ORDER BY page_no
        """)
    List<PageInfo> pages(String id);

    @Select("SELECT " + VERSION + " " + """
         FROM resume_versions WHERE id=#{id}::uuid AND document_id IN
         (SELECT id FROM resume_documents WHERE owner_id=#{owner})
        """)
    Version owned(UUID owner, String id);

    @Select("SELECT " + VERSION + " " + """
         FROM resume_versions WHERE document_id=#{doc}::uuid AND id=(
           SELECT coalesce(#{parent}::uuid,current_version_id) FROM resume_documents
           WHERE id=#{doc}::uuid AND owner_id=#{owner})
        """)
    Version parent(UUID owner, UUID doc, UUID parent);

    @Select(value = """
        INSERT INTO resume_documents AS d(id,owner_id,title,current_version_id,created_at,updated_at)
        VALUES (gen_random_uuid(),#{owner},#{title},#{version}::uuid,now(),now())
        RETURNING
        """ + DOCUMENT + ",1 AS version_count", affectData=true)
    DocumentSummary create(UUID owner,String title,String version);

    @Select(value = """
        INSERT INTO resume_versions(id,document_id,version_no,parent_version_id,source,original_name,storage_key,created_at)
        VALUES (#{id}::uuid,#{doc}::uuid,#{number},#{parent}::uuid,#{source},#{asset.originalName},#{asset.id},now())
        RETURNING
        """ + VERSION, affectData=true)
    Version insertVersion(String id,String doc,int number,String parent,String source,Asset asset);

    @Insert("""
        <script>
        INSERT INTO resume_pages(version_id,page_no,width,height,ocr_status,ocr_job_id) VALUES
        <foreach collection="pages" item="p" separator=",">
          (#{version}::uuid,#{p.no},#{p.width},#{p.height},'queued','')
        </foreach>
        </script>
        """)
    void insertPages(String version,List<Page> pages);

    @Select("SELECT current_version_id FROM resume_documents WHERE id=#{id}::uuid FOR UPDATE")
    String lock(String id);

    @Select("""
        SELECT max(version_no)+1 FROM resume_versions WHERE document_id=#{documentId}::uuid
        HAVING bool_or(id=#{id}::uuid)
        """)
    Integer nextNumber(Version parent);

    @Update("""
        UPDATE resume_documents SET current_version_id=#{version}::uuid,updated_at=now()
        WHERE id=#{doc}::uuid AND EXISTS (SELECT 1 FROM resume_versions WHERE id=#{version}::uuid AND document_id=#{doc}::uuid)
        """)
    int selectVersion(String doc,String version);

    @Update("UPDATE resume_documents SET title=#{title},updated_at=now() WHERE id=#{id} AND owner_id=#{owner}")
    int renameDocument(UUID owner, UUID id, String title);

    @Update("""
        UPDATE resume_versions v SET name=#{name} FROM resume_documents d
        WHERE v.id=#{id} AND v.document_id=d.id AND d.owner_id=#{owner}
        """)
    int renameVersion(UUID owner, UUID id, String name);

    @Select("SELECT " + DOCUMENT + """
        ,null::int AS version_count FROM resume_documents d WHERE owner_id=#{owner}
        AND id=coalesce(#{doc}::uuid,(SELECT document_id FROM resume_versions WHERE id=#{version}::uuid)) FOR UPDATE
        """)
    DocumentSummary lockForDelete(UUID owner,String doc,String version);

    @Update("UPDATE resume_versions SET parent_version_id=#{parent}::uuid WHERE parent_version_id=#{id}::uuid")
    void reparent(String id,String parent);

    String TARGET = " WHERE document_id=#{doc}::uuid AND (#{version}::uuid IS NULL OR id=#{version}::uuid)";
    String RELATED = " WHERE version_id IN (SELECT id FROM resume_versions" + TARGET + ")";

    @Delete("DELETE FROM annotations" + RELATED)
    void removeAnnotations(String doc,String version);

    @Delete("DELETE FROM job_matches" + RELATED)
    void removeMatches(String doc,String version);

    @Delete("DELETE FROM resume_pages" + RELATED)
    void removePages(String doc,String version);

    @Select(value = "DELETE FROM resume_versions" + TARGET + " RETURNING " + VERSION, affectData=true)
    List<Version> removeVersions(String doc,String version);

    @Delete("DELETE FROM resume_documents WHERE id=#{id}::uuid")
    void removeDocument(String id);
}
