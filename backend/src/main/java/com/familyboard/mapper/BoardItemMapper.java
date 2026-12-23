package com.familyboard.mapper;

import com.familyboard.dto.BoardItemDtos.BoardItemResponse;
import com.familyboard.model.BoardItem;

public final class BoardItemMapper {
  private BoardItemMapper() {}

  public static BoardItemResponse toResponse(BoardItem item) {
    return new BoardItemResponse(
        item.id, item.familyId, item.title, item.person, item.hosts,
        item.category, item.date, item.time, item.location, item.amount,
        item.actionNeeded, item.assignedTo, item.done, item.doneAt,
        item.sourceText, item.source, item.sourceMember, item.confidence);
  }
}
