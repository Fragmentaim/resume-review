package cn.byfragments.resume.document.mapper;

import cn.byfragments.resume.document.dto.DocumentSummary;
import cn.byfragments.resume.document.entity.Document;
import cn.byfragments.resume.document.entity.Version;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.UUID;

@Mapper
public interface DocumentMapper extends BaseMapper<Document> {
    String DOCUMENT = "d.id,d.title,d.current_version_id,d.created_at,d.updated_at";

    @Select("SELECT " + DOCUMENT + """
        ,count(v.id) AS version_count FROM resume_documents d
        LEFT JOIN resume_versions v ON v.document_id=d.id
        WHERE d.owner_id=#{owner} GROUP BY d.id ORDER BY d.updated_at DESC,d.id DESC
        """)
    List<DocumentSummary> summaries(@Param("owner") UUID owner);

    @Select(value = """
        INSERT INTO resume_documents AS d(id,owner_id,title,current_version_id,created_at,updated_at)
        VALUES (gen_random_uuid(),#{owner},#{title},#{version},now(),now())
        RETURNING
        """ + DOCUMENT + ",1 AS version_count", affectData=true)
    DocumentSummary create(UUID owner, String title, UUID version);

    @Select(value = """
        UPDATE resume_documents SET last_version_no=last_version_no+1, updated_at=now(),
            current_version_id=CASE WHEN #{source}='ai' AND current_version_id IS DISTINCT FROM #{parent.id}
                                    THEN current_version_id ELSE #{id} END
        WHERE id=#{parent.documentId} RETURNING last_version_no
        """, affectData=true)
    Integer reserve(Version parent, UUID id, String source);

    @Update("""
        UPDATE resume_documents d SET current_version_id=v.id, updated_at=now()
        FROM resume_versions v WHERE v.id=#{version} AND d.id=v.document_id AND d.owner_id=#{owner}
        """)
    int selectVersion(UUID owner, UUID version);

    @Update("UPDATE resume_documents SET title=#{title},updated_at=now() WHERE id=#{id} AND owner_id=#{owner}")
    int renameDocument(UUID owner, UUID id, String title);

    @Select("SELECT " + DOCUMENT + """
         FROM resume_documents d WHERE d.owner_id=#{owner}
         AND d.id=(SELECT document_id FROM resume_versions WHERE id=#{version}) FOR UPDATE
        """)
    Document lockForVersion(UUID owner, UUID version);
}
