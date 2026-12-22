package cn.byfragments.resume.parsing;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
interface OcrMapper {
    record State(int pageNo, int width, int height, String ocrStatus) {
        boolean pending() { return "queued".equals(ocrStatus) || "processing".equals(ocrStatus); }
    }

    record Task(String storageKey, String originalName, String ocrJobId, int width, int height) {}

    @Select("""
        SELECT page_no,width,height,ocr_status FROM resume_pages
        WHERE version_id=#{id}::uuid ORDER BY page_no
        """)
    List<State> states(String id);

    @Select(value = """
        UPDATE resume_pages SET ocr_status='queued',ocr_job_id=''
        WHERE version_id=#{id}::uuid AND ocr_status='failed' RETURNING page_no
        """, affectData = true)
    List<Integer> retryFailed(String id);

    @Update("UPDATE resume_pages SET ocr_status='queued' WHERE ocr_status='processing'")
    void recover();

    @Select(value = """
        UPDATE resume_pages p SET ocr_status='processing' FROM resume_versions v
        WHERE p.version_id=v.id AND p.version_id=#{versionId}::uuid AND p.page_no=#{pageNo} AND p.ocr_status='queued'
        RETURNING v.storage_key,v.original_name,p.ocr_job_id,p.width,p.height
        """, affectData = true)
    Task claim(PageQueue.Job job);

    @Update("""
        UPDATE resume_pages SET ocr_job_id=#{remoteId}
        WHERE version_id=#{job.versionId}::uuid AND page_no=#{job.pageNo}
        """)
    void submitted(PageQueue.Job job, String remoteId);

    @Update("""
        UPDATE resume_pages SET ocr_status='succeeded',ocr_blocks=#{blocks}::jsonb,width=#{width},height=#{height}
        WHERE version_id=#{job.versionId}::uuid AND page_no=#{job.pageNo}
        """)
    void complete(PageQueue.Job job, String blocks, int width, int height);

    @Update("""
        UPDATE resume_pages SET ocr_status=#{to}
        WHERE version_id=#{job.versionId}::uuid AND page_no=#{job.pageNo} AND ocr_status=#{from}
        """)
    void transition(PageQueue.Job job, String from, String to);
}
