package dev.workbench.delivery;

import dev.workbench.delivery.ExecutionViewService;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 任务执行流程图只读投影；写操作继续使用既有运行控制接口。 */
@RestController
@RequestMapping("/api/runs/{id}/execution-view")
public class ExecutionViewController {
  private final ExecutionViewService views;
  private final HandoffEdgeProjector handoffs;

  public ExecutionViewController(ExecutionViewService views, HandoffEdgeProjector handoffs) {
    this.views = views;
    this.handoffs = handoffs;
  }

  @GetMapping
  Object view(@PathVariable String id) {
    return views.view(id);
  }

  @GetMapping("/nodes/{nodeId}")
  Object node(@PathVariable String id, @PathVariable String nodeId) {
    return views.detail(id, nodeId);
  }

  /**
   * 交接边三列透视。
   *
   * <p>不带 {@code receiverKind}/{@code receiverId} 时返回该边全部出现（最新在前）；两者必须成对出现，
   * 只给一个返回 400，指定记录不属于当前运行与边返回 404。
   */
  @GetMapping("/handoff-edges/{fromNodeId}/{toNodeId}")
  Object handoffEdge(
      @PathVariable String id,
      @PathVariable String fromNodeId,
      @PathVariable String toNodeId,
      @RequestParam(name = "receiverKind", required = false) String receiverKind,
      @RequestParam(name = "receiverId", required = false) String receiverId) {
    boolean hasKind = receiverKind != null && !receiverKind.isBlank();
    boolean hasId = receiverId != null && !receiverId.isBlank();
    if (hasKind != hasId)
      throw new IllegalArgumentException("receiverKind 与 receiverId 必须同时提供。");
    var occurrences = handoffs.occurrences(id, fromNodeId, toNodeId);
    if (!hasKind) {
      // 尚未认领的真实边也必须 200 空态：Map.of 不接受 null，这里用可变 Map 保留 latest=null。
      var response = new java.util.LinkedHashMap<String, Object>();
      response.put("occurrences", occurrences);
      response.put("latest", occurrences.isEmpty() ? null : occurrences.getFirst());
      return response;
    }
    return handoffs.detail(
        id,
        fromNodeId,
        toNodeId,
        HandoffEdgeProjector.normalizeKind(receiverKind),
        receiverId.strip());
  }

  @ExceptionHandler(EmptyResultDataAccessException.class)
  @ResponseStatus(HttpStatus.NOT_FOUND)
  Object notFound() {
    return java.util.Map.of("message", "记录不存在。");
  }

  @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
  @ResponseStatus(HttpStatus.BAD_REQUEST)
  Object invalid(RuntimeException e) {
    return java.util.Map.of("message", e.getMessage() == null ? "请求无效。" : e.getMessage());
  }
}
