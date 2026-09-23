import { useEffect } from "react";
import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { useSession } from "../../app/SessionProvider";
import { StatusBadge } from "../../shared/components/StatusBadge";
import { SearchFilter } from "../../shared/filters/SearchFilter";
import { useListUrlFilters } from "../../shared/filters/useListUrlFilters";
import { formatRiyadhDateTime } from "../../shared/format/dates";
import { LtrValue } from "../../shared/format/identifiers";
import { PaginatedTable, type TableColumn } from "../../shared/tables/PaginatedTable";
import { pageCount } from "../../shared/tables/page";
import { listTasks, type TaskStatus, type TaskSummary } from "./taskApi";
import "./tasks.css";

const FILTERS = ["status", "myInProgress"] as const;
const tabs: { status: TaskStatus; label: string }[] = [
  { status: "CREATED", label: "جديدة" },
  { status: "IN_PROGRESS", label: "قيد التنفيذ" },
  { status: "COMPLETED", label: "مكتملة" },
  { status: "FAILED", label: "فاشلة" },
];
const badges = { CREATED: "created", IN_PROGRESS: "in_progress",
  COMPLETED: "completed", FAILED: "failed" } as const;

export function TaskQueue() {
  const { me } = useSession();
  const filters = useListUrlFilters(FILTERS);
  const status = tabs.find((tab) => tab.status === filters.extra.status)?.status ?? "CREATED";
  const personal = status === "IN_PROGRESS" && filters.extra.myInProgress === "true";
  const request = { page: filters.page, size: filters.size, search: filters.search,
    status, myInProgress: personal };
  const tasks = useQuery({ queryKey: ["tasks", me?.id, request],
    queryFn: ({ signal }) => listTasks(request, signal), enabled: Boolean(me), retry: false });

  useEffect(() => {
    if (tasks.data && filters.page >= pageCount(tasks.data.totalElements, filters.size)) {
      filters.setPage(pageCount(tasks.data.totalElements, filters.size) - 1);
    }
  }, [tasks.data, filters.page, filters.size, filters.setPage]);

  const columns: TableColumn<TaskSummary>[] = [
    { key: "number", heading: "رقم المهمة", render: (task) =>
      <Link to={`/tasks/${encodeURIComponent(task.id)}`}><LtrValue>{task.displayNumber}</LtrValue></Link> },
    { key: "title", heading: "المهمة", render: (task) => <strong>{task.title}</strong> },
    { key: "status", heading: "الحالة", render: (task) =>
      <StatusBadge status={badges[task.status]} /> },
    { key: "creator", heading: "المنشئ", render: (task) => task.creatorName },
    { key: "technician", heading: "الفني", render: (task) =>
      task.technicianName ?? "لم يبدأ التنفيذ" },
    { key: "created", heading: "أُنشئت", render: (task) =>
      formatRiyadhDateTime(task.createdAt) },
    { key: "open", heading: "التفاصيل", render: (task) =>
      <Link to={`/tasks/${encodeURIComponent(task.id)}`}>عرض المهمة</Link> },
  ];

  return <section className="task-queue" aria-labelledby="tasks-title">
    <div className="task-queue__heading"><div><h1 id="tasks-title">المهام</h1>
      <p>تُعرض المهام التي تسمح بها صلاحيتك فقط. حالة الإنتاج مستقلة عن الطلبات والسداد.</p>
    </div>{me?.permissions.includes("tasks.create") &&
      <Link to="/tasks/new">إنشاء مهمة ورفع ملفات التصميم</Link>}</div>
    <nav className="task-queue__tabs" aria-label="حالات المهام">
      {tabs.map((tab) => <button key={tab.status} type="button"
        aria-current={status === tab.status ? "page" : undefined}
        onClick={() => filters.setFilter("status", tab.status)}>{tab.label}</button>)}
    </nav>
    <div className="task-queue__filters">
      <SearchFilter label="ابحث برقم المهمة أو عنوانها" value={filters.searchInput}
        onChange={filters.setSearchInput} onSubmit={filters.submitSearch}
        onClear={filters.clearSearch} />
      {status === "IN_PROGRESS" && me?.permissions.includes("tasks.start") &&
        <label className="task-queue__personal"><input type="checkbox" checked={personal}
          onChange={(event) => filters.setFilter("myInProgress",
            event.target.checked ? "true" : "")} />مهامي قيد التنفيذ</label>}
    </div>
    <PaginatedTable caption="قائمة المهام المسموح بها" columns={columns}
      pageData={tasks.data} page={filters.page} size={filters.size}
      pending={tasks.isPending} error={tasks.error}
      onRetry={() => { void tasks.refetch(); }} onPageChange={filters.setPage}
      onSizeChange={filters.setSize} rowKey={(task) => task.id}
      emptyMessage="لا توجد مهام مطابقة لهذه الحالة أو الفلاتر." />
  </section>;
}
