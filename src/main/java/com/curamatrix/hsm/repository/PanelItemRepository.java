package com.curamatrix.hsm.repository;

import com.curamatrix.hsm.entity.PanelItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PanelItemRepository extends JpaRepository<PanelItem, Long> {

    List<PanelItem> findByPanelIdOrderByDisplayOrderAsc(Long panelId);

    void deleteByPanelId(Long panelId);
}
