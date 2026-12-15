package com.safetics.plans;

import java.time.LocalDate;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.safetics.plans.PlanDtos.PeoplePlanView;
import com.safetics.plans.PlanDtos.PlanItemRequest;
import com.safetics.plans.PlanDtos.PlanSaveResult;
import com.safetics.plans.PlanDtos.PlanView;

import io.swagger.v3.oas.annotations.tags.Tag;

/** План обладнання (календар проєкту). Права — у {@link EquipmentPlanService}. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "plans")
public class PlanController {

    private final EquipmentPlanService plans;

    public PlanController(EquipmentPlanService plans) {
        this.plans = plans;
    }

    @GetMapping("/projects/{projectId}/plan")
    public PlanView view(@PathVariable("projectId") UUID projectId,
                         @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                         @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return plans.view(projectId, from, to);
    }

    /** Календар персоналу: люди проєкту × дні, їхні задачі й участь у бригадах змін. */
    @GetMapping("/projects/{projectId}/plan/people")
    public PeoplePlanView people(@PathVariable("projectId") UUID projectId,
                                 @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return plans.people(projectId, from, to);
    }

    @PostMapping("/projects/{projectId}/plan")
    @ResponseStatus(HttpStatus.CREATED)
    public PlanSaveResult create(@PathVariable("projectId") UUID projectId, @Valid @RequestBody PlanItemRequest request) {
        return plans.create(projectId, request);
    }

    @PutMapping("/plan/{id}")
    public PlanSaveResult update(@PathVariable("id") UUID id, @Valid @RequestBody PlanItemRequest request) {
        return plans.update(id, request);
    }

    @DeleteMapping("/plan/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable("id") UUID id) {
        plans.delete(id);
    }
}
