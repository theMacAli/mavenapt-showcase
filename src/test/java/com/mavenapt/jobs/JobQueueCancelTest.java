package com.mavenapt.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mavenapt.entity.T_JOB;
import com.mavenapt.repository.JobRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class JobQueueCancelTest {
  @Mock JobRepository jobRepository;
  @Mock ApplicationContext applicationContext;

  @Test
  void cancellingRunsTheHandlersHookWithItsPayload() {
    List<String> cancelled = new ArrayList<>();
    JobHandler<StreamPipeline.TranscodePayload> handler = new JobHandler<>() {
      public JobType type() { return JobType.TRANSCODE; }
      public Class<StreamPipeline.TranscodePayload> payloadType() { return StreamPipeline.TranscodePayload.class; }
      public void handle(StreamPipeline.TranscodePayload p, JobContext c) {}
      public void onCancelled(T_JOB job, StreamPipeline.TranscodePayload p, String reason) {
        cancelled.add(p.videoId() + ":" + p.streamToken() + ":" + reason);
      }
    };
    T_JOB job = new T_JOB();
    job.setId(5L);
    job.setType(JobType.TRANSCODE);
    job.setStatus(JobStatus.QUEUED);
    job.setPayload("{\"videoId\":7,\"streamToken\":\"t1\"}");
    when(jobRepository.findById(5L)).thenReturn(Optional.of(job));
    when(jobRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(applicationContext.getBeansOfType(JobHandler.class)).thenReturn(Map.of("transcode", handler));

    JobQueue queue = new JobQueue();
    ReflectionTestUtils.setField(queue, "jobRepository", jobRepository);
    ReflectionTestUtils.setField(queue, "objectMapper", new ObjectMapper());
    ReflectionTestUtils.setField(queue, "applicationContext", applicationContext);
    queue.cancel(5L);

    assertThat(job.getStatus()).isEqualTo(JobStatus.CANCELLED);
    assertThat(cancelled).containsExactly("7:t1:Cancelled by admin");
  }
}
