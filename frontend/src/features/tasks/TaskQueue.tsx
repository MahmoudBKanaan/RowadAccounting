import { useEffect, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { SearchFilter } from "../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { LtrValue } from "../../shared/format/identifiers";
import { TaskSoundStatus } from "../../shared/notifications/SoundActivation";
import { PaginatedTable, type TableColumn } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { listTasks, type TaskStatus, type TaskSummary } from "./taskApi";
import { riyadhCalendarDay, taskCreatedBounds, taskDateRanges,
  type TaskDateRange } from "./taskDateFilters";
import { TaskDeadline } from "./TaskDeadline";
import "./tasks.css";

const FILTERS = ["status", "myInProgress", "dateRange"] as const;
const tabs: { status: TaskStatus | "NOT_COMPLETED" | "ALL"; label: string }[] = [
  { status: "NOT_COMPLETED", label: "الكل عدا المكتملة" },
  { status: "CREATED", label: "جديدة" },
  { status: "IN_PROGRESS", label: "قيد التنفيذ" },
  { status: "COMPLETED", label: "مكتملة" },
  { status: "FAILED", label: "فاشلة" },
  { status: "ALL", label: "جميع الحالات" },
];
const badges = { CREATED: "created", IN_PROGRESS: "in_progress",
  COMPLETED: "completed", FAILED: "failed" } as const;

export function TaskQueue() {
  const { me } = useSession();
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [today, setToday] = useState(riyadhCalendarDay);
  const filters = useListUrlFilters(FILTERS);
  const status = tabs.find((tab) => tab.status === filters.extra.status)?.status ?? "NOT_COMPLETED";
  const dateRange: TaskDateRange = taskDateRanges.find(
    (range) => range.value === filters.extra.dateRange)?.value ?? "LAST_7_DAYS";
  const personal = status === "IN_PROGRESS" && filters.extra.myInProgress === "true";
  const activeFilterCount = Number(status !== "NOT_COMPLETED") + Number(Boolean(filters.search))
    + Number(personal) + Number(dateRange !== "LAST_7_DAYS");
  const specialistPriority = Boolean(me?.permissions.includes("tasks.start"))
    && (status === "CREATED" || status === "IN_PROGRESS");
  const request = { page: filters.page, size: filters.size, search: filters.search,
    status: status === "ALL" ? undefined : status, myInProgress: personal,
    deadlinePriority: specialistPriority, ...taskCreatedBounds(dateRange, today) };
  const tasks = useQuery({ queryKey: ["tasks", me?.id, request],
    queryFn: ({ signal }) => listTasks(request, signal), enabled: Boolean(me), retry: false });

  useEffect(() => {
    const timer = window.setInterval(() => setToday(riyadhCalendarDay()), 60_000);
    return () => window.clearInterval(timer);
  }, []);

  useEffect(() => {
    if (tasks.data && filters.page >= pageCount(tasks.data.totalElements, filters.size)) {
      filters.setPage(pageCount(tasks.data.totalElements, filters.size) - 1);
    }
  }, [tasks.data, filters.page, filters.size, filters.setPage]);

  const columns: TableColumn<TaskSummary>[] = [
    { key: "number", heading: "رقم المهمة", render: (task) =>
      <Link className="task-queue__number-link" to={`/tasks/${encodeURIComponent(task.id)}`}>
        <LtrValue>{task.displayNumber}</LtrValue></Link> },
    { key: "title", heading: "المهمة", render: (task) => <strong>{task.title}</strong> },
    { key: "status", heading: "الحالة", render: (task) =>
      <StatusBadge status={badges[task.status]} /> },
    { key: "creator", heading: "المنشئ", render: (task) => task.creatorName },
    { key: "technician", heading: "الفني", render: (task) =>
      task.technicianName ?? "لم يبدأ التنفيذ" },
    { key: "created", heading: "أُنشئت", render: (task) =>
      formatRiyadhDateTime(task.createdAt) },
    { key: "deadline", heading: "مهلة التسليم", render: (task) =>
      <TaskDeadline deadline={task.deliveryDeadlineAt}
        active={task.status === "CREATED" || task.status === "IN_PROGRESS"} /> },
    { key: "open", heading: "التفاصيل", className: "task-table__actions-cell", render: (task) =>
      <Link className="task-queue__view-link" to={`/tasks/${encodeURIComponent(task.id)}`}>
        عرض المهمة</Link> },
  ];

  return <section className="task-queue" aria-labelledby="tasks-title">
    <div className="task-queue__heading"><div><h1 id="tasks-title">المهام</h1>
      <p>تُعرض المهام التي تسمح بها صلاحيتك فقط. حالة الإنتاج مستقلة عن الطلبات والسداد.</p>
    </div><div className="task-queue__actions">
      {me?.permissions.includes("tasks.create") &&
        <Link className="task-queue__create" to="/tasks/new">
          <span className="task-queue__create-icon" aria-hidden="true">+</span>
          إنشاء مهمة ورفع ملفات التصميم</Link>}
      <button className="task-queue__filter-toggle" type="button"
        aria-label={filtersOpen ? "إخفاء فلاتر المهام" : "إظهار فلاتر المهام"}
        aria-controls="task-queue-filter-card" aria-expanded={filtersOpen}
        onClick={() => setFiltersOpen((open) => !open)}>
        <span aria-hidden="true">☷</span> الفلاتر
        {activeFilterCount > 0 && <span className="task-queue__filter-count">{activeFilterCount}</span>}
      </button>
    </div></div>
    {me && (me.permissions.includes("tasks.read.own") || me.permissions.includes("tasks.read.all"))
      && <TaskSoundStatus />}
    <section className="task-queue__filter-card" id="task-queue-filter-card"
      aria-label="فلاتر المهام" hidden={!filtersOpen}>
      <div className="task-queue__filter-heading"><div>
        <h2>تصفية المهام</h2>
        <p>ابحث وحدد الحالة وتاريخ الإنشاء لعرض المهام التي تحتاجها.</p>
      </div><button type="button" className="task-queue__filter-reset"
        onClick={filters.resetFilters} disabled={activeFilterCount === 0}>استعادة الافتراضي</button></div>
      <div className="task-queue__filter-layout">
        <SearchFilter label="ابحث برقم المهمة أو عنوانها" value={filters.searchInput}
          onChange={filters.setSearchInput} onSubmit={filters.submitSearch}
          onClear={filters.clearSearch} />
        <fieldset className="task-queue__status-filter"><legend>حالة المهمة</legend>
          <div className="task-queue__tabs" role="group" aria-label="حالات المهام">
            {tabs.map((tab) => <button key={tab.status} type="button"
              aria-pressed={status === tab.status}
              onClick={() => filters.setFilter("status", tab.status,
                tab.status === "IN_PROGRESS" ? [] : ["myInProgress"])}>{tab.label}</button>)}
          </div>
          {status === "IN_PROGRESS" && me?.permissions.includes("tasks.start") &&
            <label className="task-queue__personal"><input type="checkbox" checked={personal}
              onChange={(event) => filters.setFilter("myInProgress",
                event.target.checked ? "true" : "")} />مهامي قيد التنفيذ</label>}
        </fieldset>
        <fieldset className="task-queue__date-filter"><legend>تاريخ إنشاء المهمة</legend>
          <label htmlFor="task-queue-date-range">الفترة</label>
          <select id="task-queue-date-range" value={dateRange}
            onChange={(event) => filters.setFilter("dateRange", event.target.value)}>
            {taskDateRanges.map((range) => <option key={range.value} value={range.value}>
              {range.label}</option>)}
          </select>
          <p>تُحسب الأيام بتوقيت الرياض، وتشمل اليوم الحالي.</p>
        </fieldset>
      </div>
    </section>
    <div className="task-queue__applied-filters" aria-label="الفلاتر المطبقة">
      <span>الحالة: {tabs.find((tab) => tab.status === status)?.label}</span>
      <span>تاريخ الإنشاء: {taskDateRanges.find((range) => range.value === dateRange)?.label}</span>
      {filters.search && <span>البحث: {filters.search}</span>}
    </div>
    {specialistPriority && <p>المهام الأقرب لموعد التسليم تظهر أولاً.</p>}
    <PaginatedTable caption="قائمة المهام المسموح بها" columns={columns}
      pageData={tasks.data} page={filters.page} size={filters.size}
      pending={tasks.isPending} error={tasks.error}
      onRetry={() => { void tasks.refetch(); }} onPageChange={filters.setPage}
      onSizeChange={filters.setSize} rowKey={(task) => task.id}
      emptyMessage="لا توجد مهام مطابقة لهذه الحالة أو الفلاتر." className="task-table"
      mobileCards />
  </section>;
}
